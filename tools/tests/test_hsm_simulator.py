"""Le HSM simulé, éprouvé de l'extérieur comme un vrai processus (lot 2).

Ces tests complètent ceux du module Java : ils lancent le service tel qu'il sera lancé en local,
vérifient ses signatures avec une bibliothèque indépendante (eth-account) et contrôlent ce qui se
passe d'un lancement à l'autre.
"""

import json

import pytest
import rlp
from eth_account import Account
from eth_account.typed_transactions import TypedTransaction
from eth_utils import keccak, to_checksum_address

from proof import hsm, stack
from proof.hsm import HsmProcess

SECP256K1_ORDER = 0xFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141
RECIPIENT = "0x70997970c51812dc3a010c7d01b50e0d17dc79c8"


@pytest.fixture(scope="module", autouse=True)
def built_jar():
    stack.build_services()


@pytest.fixture
def data_dir(tmp_path):
    return tmp_path / "hsm"


@pytest.fixture
def running(data_dir):
    process = HsmProcess(data_dir).wait_until_ready()
    yield process
    process.stop()


def journal(data_dir) -> list:
    lines = (data_dir / "journal.jsonl").read_text(encoding="utf-8").splitlines()
    return [json.loads(line) for line in lines]


def address_of(public_key: bytes) -> str:
    return "0x" + keccak(public_key[1:])[12:].hex()


def test_signature_makes_a_transaction_an_independent_library_attributes_to_the_key(running):
    """Le HSM signe un condensat ; eth-account retrouve, dans la transaction assemblée, l'adresse de sa clé."""
    key_ref = running.create_key()
    public_key = running.public_key(key_ref)
    fields = {
        "type": 2, "chainId": 31337, "nonce": 0, "maxPriorityFeePerGas": 10**9, "maxFeePerGas": 3 * 10**9,
        "gas": 21000, "to": to_checksum_address(RECIPIENT), "value": 25 * 10**16, "data": b"", "accessList": [],
    }
    digest = bytes(TypedTransaction.from_dict(fields).hash())

    signature = running.sign(key_ref, digest)

    r, s = int.from_bytes(signature[:32], "big"), int.from_bytes(signature[32:], "big")
    s = min(s, SECP256K1_ORDER - s)  # forme basse, comme le fera la passerelle
    unsigned = [
        fields["chainId"], fields["nonce"], fields["maxPriorityFeePerGas"], fields["maxFeePerGas"], fields["gas"],
        bytes.fromhex(RECIPIENT[2:]), fields["value"], b"", [],
    ]
    recovered = {
        Account.recover_transaction(b"\x02" + rlp.encode(unsigned + [y_parity, r, s])).lower()
        for y_parity in (0, 1)
    }
    assert len(public_key) == 65 and public_key[0] == 4
    assert len(signature) == 64
    assert address_of(public_key) in recovered


def test_call_without_the_token_is_refused(running):
    key_ref = running.create_key()

    answers = [
        running.call("POST", "/hsm/v1/keys", token=None),
        running.call("GET", f"/hsm/v1/keys/{key_ref}/public", token=None),
        running.call("POST", f"/hsm/v1/keys/{key_ref}/sign", {"digest": "ab" * 32}, token=None),
        running.call("POST", "/hsm/v1/keys", token="un-autre-jeton-0123456789abcdef-012345"),
    ]

    assert [answer.status_code for answer in answers] == [401, 401, 401, 401]
    assert all(answer.json() == {"error": "HSM_UNAUTHORIZED"} for answer in answers)
    assert running.call("GET", "/hsm/v1/status", token=None).json() == {"service": "hsm-simulator", "status": "UP"}


def test_no_export_import_or_deletion(running):
    key_ref = running.create_key()

    answers = [
        running.call("GET", f"/hsm/v1/keys/{key_ref}"),
        running.call("GET", f"/hsm/v1/keys/{key_ref}/private"),
        running.call("POST", "/hsm/v1/keys/import", {"privateKey": "01" * 32}),
        running.call("DELETE", f"/hsm/v1/keys/{key_ref}"),
        running.call("GET", "/hsm/v1/keys"),
    ]

    assert all(answer.status_code in (404, 405) for answer in answers)
    assert len(running.public_key(key_ref)) == 65


def test_keys_survive_a_restart_and_the_journal_goes_on(data_dir):
    first = HsmProcess(data_dir).wait_until_ready()
    try:
        key_ref = first.create_key()
        public_key = first.public_key(key_ref)
        signature = first.sign(key_ref, bytes(32))
    finally:
        first.stop()

    second = HsmProcess(data_dir).wait_until_ready()
    try:
        assert second.public_key(key_ref) == public_key
        assert second.sign(key_ref, bytes(32)) == signature
    finally:
        second.stop()

    entries = journal(data_dir)
    assert [entry["seq"] for entry in entries] == list(range(1, len(entries) + 1))
    assert [entry["event"] for entry in entries] == [
        "STARTED", "KEY_CREATED", "PUBLIC_KEY_READ", "DIGEST_SIGNED", "STARTED", "PUBLIC_KEY_READ", "DIGEST_SIGNED",
    ]
    assert entries[4]["detail"].startswith("1 clé")


def test_key_material_and_secrets_are_not_on_disk_in_clear(running, data_dir):
    key_ref = running.create_key()
    running.sign(key_ref, bytes(32))

    store = json.loads((data_dir / "keystore.json").read_text(encoding="utf-8"))
    everything = "".join(path.read_text(encoding="utf-8") for path in data_dir.iterdir())

    assert set(store["keys"][key_ref]) == {"createdAt", "publicKey", "iv", "ciphertext"}
    assert len(bytes.fromhex(store["keys"][key_ref]["ciphertext"])) == 32 + 16  # clé chiffrée + étiquette
    assert hsm.ACCESS_TOKEN not in everything and hsm.MASTER_KEY not in everything
    assert hsm.ACCESS_TOKEN not in running.output() and hsm.MASTER_KEY not in running.output()


@pytest.mark.parametrize(
    "secrets, message",
    [
        ({"access_token": None}, "HSM_ACCESS_TOKEN"),
        ({"access_token": "court"}, "HSM_ACCESS_TOKEN"),
        ({"master_key": None}, "HSM_MASTER_KEY"),
        ({"master_key": "pas-une-clé"}, "HSM_MASTER_KEY"),
    ],
    ids=["no-token", "short-token", "no-master-key", "malformed-master-key"],
)
def test_service_does_not_start_without_its_secrets(data_dir, secrets, message):
    data_dir.mkdir(parents=True)
    process = HsmProcess(data_dir, **secrets)

    exit_code = process.wait_for_exit()

    assert exit_code != 0
    assert message in process.output()
    # Un secret mal saisi n'est pas recopié dans le message d'erreur.
    for value in secrets.values():
        assert value is None or value not in process.output()


def test_service_does_not_start_with_another_master_key(data_dir):
    first = HsmProcess(data_dir).wait_until_ready()
    first.create_key()
    first.stop()

    process = HsmProcess(data_dir, master_key="b1" * 32)

    assert process.wait_for_exit() != 0
    assert "clé maîtresse" in process.output()


def test_service_does_not_start_on_a_modified_journal(data_dir):
    first = HsmProcess(data_dir).wait_until_ready()
    key_ref = first.create_key()
    first.sign(key_ref, bytes(32))
    first.stop()
    path = data_dir / "journal.jsonl"
    lines = path.read_text(encoding="utf-8").splitlines()
    # On retire du journal la ligne de création de la clé.
    lines = [line for line in lines if "KEY_CREATED" not in line]
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")

    process = HsmProcess(data_dir)

    assert process.wait_for_exit() != 0
    assert "journal altéré" in process.output()
