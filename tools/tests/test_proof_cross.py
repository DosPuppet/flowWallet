"""Preuves croisées du lot 0, sur des signatures fraîches à chaque lancement.

1. Le même objet, signé par chacun des trois langages, est vérifié par les trois.
2. Un fichier de clé écrit d'un côté (Python ou navigateur) est lu de l'autre, et la clé relue
   signe un objet que les trois langages vérifient.
"""

import json

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec

from custody import b64, envelope, keyfile
from custody.errors import ProtocolError

TYP = "custody.intent"


def verify_python(data: bytes, keys: list) -> str:
    try:
        envelope.open_envelope(data, keys, TYP)
        return "OK"
    except ProtocolError as exc:
        return exc.code


def verify_everywhere(data: bytes, keys: list, java_tool, chromium) -> dict:
    """Résultat de la vérification dans chacun des trois langages."""
    return {
        "python": verify_python(data, keys),
        "java": java_tool.verify(data, keys, TYP),
        "chromium": chromium.call(
            "verify", {"envelope": b64.encode(data), "keys": keys, "expectedTyp": TYP}
        ),
    }


def tamper(data: bytes) -> bytes:
    """Change le montant dans le contenu, sans toucher aux signatures."""
    document = json.loads(data)
    payload = b64.decode(document["payload"]).replace(b"250000000000000000", b"950000000000000000")
    document["payload"] = b64.encode(payload)
    return json.dumps(document).encode()


ALL_OK = {"python": "OK", "java": "OK", "chromium": "OK"}
ALL_REFUSED = {"python": "ENV_SIG_INVALID", "java": "ENV_SIG_INVALID", "chromium": "ENV_SIG_INVALID"}


def sign_with_python(payload, test_keys, java_tool, chromium):
    key = serialization.load_der_private_key(b64.decode(test_keys["bruno"]["pkcs8"]), None)
    return envelope.sign(payload, [key]), [envelope.public_entry(key)]


def sign_with_java(payload, test_keys, java_tool, chromium):
    bruno = test_keys["bruno"]
    return java_tool.sign(payload, bruno["pkcs8"], bruno["pub"]), [{"alg": "ES256", "pub": bruno["pub"]}]


def sign_with_chromium(payload, test_keys, java_tool, chromium):
    # La clé est créée dans le navigateur, non extractible : seule sa partie publique en sort.
    signed = chromium.call("generateAndSign", {"payload": b64.encode(payload)})
    return b64.decode(signed["envelope"]), [signed["key"]]


@pytest.mark.parametrize(
    "sign", [sign_with_python, sign_with_java, sign_with_chromium], ids=["python", "java", "chromium"]
)
def test_object_signed_by_one_language_is_verified_by_all(sign, sample_payload, test_keys, java_tool, chromium):
    data, keys = sign(sample_payload, test_keys, java_tool, chromium)

    assert verify_everywhere(data, keys, java_tool, chromium) == ALL_OK
    assert verify_everywhere(tamper(data), keys, java_tool, chromium) == ALL_REFUSED


def test_keyfile_written_by_python_is_read_by_browser(sample_payload, java_tool, chromium):
    password = "Fichier de démonstration — écrit par Python"
    key = ec.generate_private_key(ec.SECP256R1())
    file = keyfile.create(key, password)

    signed = chromium.call(
        "signWithKeyFile",
        {"keyfile": b64.encode(file), "password": password, "payload": b64.encode(sample_payload)},
    )

    keys = [envelope.public_entry(key)]
    assert verify_everywhere(b64.decode(signed["envelope"]), keys, java_tool, chromium) == ALL_OK


def test_keyfile_written_by_browser_is_read_by_python(sample_payload, java_tool, chromium):
    password = "Fichier d'export — écrit par le navigateur"
    created = chromium.call("createKeyFile", {"password": password})

    key = keyfile.open_keyfile(b64.decode(created["keyfile"]), password)
    data = envelope.sign(sample_payload, [key])

    assert envelope.public_entry(key) == created["key"]
    assert verify_everywhere(data, [created["key"]], java_tool, chromium) == ALL_OK


def test_keyfile_needs_its_password_on_both_sides(chromium):
    password = "Bon mot de passe"
    created = chromium.call("createKeyFile", {"password": password})
    written_by_python = keyfile.create(ec.generate_private_key(ec.SECP256R1()), password)

    with pytest.raises(ProtocolError) as refusal:
        keyfile.open_keyfile(b64.decode(created["keyfile"]), "Mauvais mot de passe")
    in_browser = chromium.call(
        "openKeyFile", {"keyfile": b64.encode(written_by_python), "password": "Mauvais mot de passe"}
    )

    assert refusal.value.code == "KEYFILE_DECRYPT"
    assert in_browser["result"] == "KEYFILE_DECRYPT"
