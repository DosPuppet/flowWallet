"""La passerelle de signature, éprouvée de l'extérieur avec de vrais processus (lot 3).

Critère du plan : un script Python monte un dossier et obtient un transfert sur le nœud local ;
arrêt brutal entre enregistrement et diffusion, puis reprise ; deux envois simultanés.

La pile lancée ici est celle de la version locale : nœud anvil, HSM simulé, passerelle avec sa
base PostgreSQL embarquée. Rien n'est simulé entre eux.
"""

import threading
from types import SimpleNamespace

import pytest

from proof import stack
from proof.scenario import QUARTER_ETH, RECIPIENT, Scenario, content_hash, encoded

ETH = 10**18


@pytest.fixture(scope="module", autouse=True)
def built_jars():
    stack.build_services()


def start(tmp_path, *, through_proxy: bool = False) -> SimpleNamespace:
    """Lance nœud, HSM et passerelle, publie la configuration de démonstration et alimente le compte."""
    scenario = Scenario()
    anvil = stack.Anvil(tmp_path)
    proxy = stack.RpcProxy(anvil.url) if through_proxy else None
    hsm = stack.Hsm(tmp_path)
    initial = scenario.initial()
    rpc_url = proxy.url if proxy else anvil.url
    gateway = stack.Gateway(tmp_path, anchor=content_hash(initial), hsm_url=hsm.url, rpc_url=rpc_url)
    s = SimpleNamespace(scenario=scenario, anvil=anvil, proxy=proxy, hsm=hsm, gateway=gateway, tmp_path=tmp_path,
                        anchor=content_hash(initial), rpc_url=rpc_url)

    assert gateway.call("POST", "/gateway/v1/config-versions", {"config": encoded(initial), "approvals": []}).status_code == 200
    key = gateway.call("POST", "/gateway/v1/keys").json()
    s.key_ref, s.account = key["keyRef"], key["address"]
    version = scenario.world.sign(scenario.demo_content(s.anchor, s.key_ref, s.account))
    s.config_hash = content_hash(version)
    approvals = [encoded(scenario.approval(admin, s.config_hash, 1)) for admin in ("alice", "albert")]
    published = gateway.call("POST", "/gateway/v1/config-versions", {"config": encoded(version), "approvals": approvals})
    assert published.status_code == 200, published.text
    anvil.fund(s.account, 10 * ETH)
    return s


def stop(s: SimpleNamespace) -> None:
    s.gateway.stop()
    s.hsm.stop()
    if s.proxy:
        s.proxy.stop()
    s.anvil.stop()


@pytest.fixture
def running(tmp_path):
    s = start(tmp_path)
    yield s
    stop(s)


def signed_digests(s) -> list:
    return [entry["digest"] for entry in s.hsm.journal() if entry["event"] == "DIGEST_SIGNED"]


def test_dossier_built_in_python_gives_a_transfer_on_the_local_node(running):
    s = running
    before = s.anvil.balance(RECIPIENT)
    dossier = s.scenario.dossier(s.config_hash)

    answer = s.gateway.call("POST", "/gateway/v1/executions", dossier["body"])
    done = s.gateway.wait_for_state(dossier["intentHash"], "CONFIRMED")

    assert answer.status_code == 200, answer.text
    assert answer.json()["state"] in ("BROADCAST", "CONFIRMED")
    assert s.anvil.balance(RECIPIENT) - before == QUARTER_ETH
    assert s.anvil.nonce(s.account) == 1
    receipt = s.anvil.rpc("eth_getTransactionReceipt", done["confirmedTxHash"])
    assert receipt["status"] == "0x1" and receipt["from"] == s.account and receipt["type"] == "0x2"
    # Le HSM n'a signé qu'un condensat, et la configuration publiée est lisible sans jeton.
    assert len(signed_digests(s)) == 1
    head = s.gateway.call("GET", "/gateway/v1/config/head", token=None).json()
    assert head["seq"] == 1 and head["hash"] == s.config_hash


def test_refused_dossier_makes_the_hsm_sign_nothing(running):
    s = running
    dossier = s.scenario.dossier(s.config_hash)
    body = dict(dossier["body"], validations=dossier["body"]["validations"][:2])  # une seule validation à l'étape 2

    answer = s.gateway.call("POST", "/gateway/v1/executions", body)
    without_token = s.gateway.call("POST", "/gateway/v1/executions", dossier["body"], token=None)

    assert (answer.status_code, answer.json()) == (422, {"error": "TX_QUORUM_NOT_MET"})
    assert (without_token.status_code, without_token.json()) == (401, {"error": "GW_UNAUTHORIZED"})
    assert s.gateway.execution(dossier["intentHash"]) == {"error": "GW_EXECUTION_UNKNOWN"}
    assert signed_digests(s) == []
    assert s.anvil.nonce(s.account) == 0


def test_brutal_stop_between_recording_and_broadcast_then_resume(tmp_path):
    s = start(tmp_path, through_proxy=True)
    try:
        before = s.anvil.balance(RECIPIENT)
        dossier = s.scenario.dossier(s.config_hash)
        s.proxy.hold_broadcast = True

        # La passerelle signe, enregistre la transaction signée, puis tente de la diffuser : le
        # relais retient cette requête. C'est à cet instant précis qu'on tue la passerelle.
        pending = threading.Thread(
            target=lambda: _ignore_errors(lambda: s.gateway.call("POST", "/gateway/v1/executions", dossier["body"], timeout=60)))
        pending.start()
        assert s.proxy.broadcast_seen.wait(30), "la passerelle n'a pas tenté de diffuser"
        s.gateway.kill()
        pending.join(30)

        # Rien n'a atteint le nœud ; le HSM, lui, a bien signé.
        assert s.anvil.nonce(s.account) == 0
        assert s.anvil.balance(RECIPIENT) == before
        assert len(signed_digests(s)) == 1

        # Redémarrage sur la même base : la passerelle reprend l'exécution d'elle-même.
        s.proxy.hold_broadcast = False
        s.gateway = stack.Gateway(tmp_path, anchor=s.anchor, hsm_url=s.hsm.url, rpc_url=s.rpc_url)
        done = s.gateway.wait_for_state(dossier["intentHash"], "CONFIRMED")

        assert s.anvil.balance(RECIPIENT) - before == QUARTER_ETH
        assert s.anvil.nonce(s.account) == 1
        assert done["attempts"] == 1
        # Le même condensat a été signé (au plus) une seconde fois : jamais un autre.
        assert len(set(signed_digests(s))) == 1
        # Représenter le dossier ne déclenche pas un second transfert.
        again = s.gateway.call("POST", "/gateway/v1/executions", dossier["body"]).json()
        assert again["state"] == "CONFIRMED" and again["confirmedTxHash"] == done["confirmedTxHash"]
        assert s.anvil.balance(RECIPIENT) - before == QUARTER_ETH
        # La chaîne de configuration a été relue et revérifiée au redémarrage.
        assert s.gateway.call("GET", "/gateway/v1/config/head", token=None).json()["hash"] == s.config_hash
    finally:
        stop(s)


def _ignore_errors(action):
    try:
        action()
    except Exception:  # noqa: BLE001 - la connexion est coupée quand la passerelle est tuée
        pass


def test_two_simultaneous_sends_from_the_same_account(running):
    s = running
    s.anvil.set_automine(False)
    before = s.anvil.balance(RECIPIENT)
    first, second = s.scenario.dossier(s.config_hash), s.scenario.dossier(s.config_hash, amount_wei=QUARTER_ETH // 2)
    answers = {}

    def send(name, dossier):
        answers[name] = s.gateway.call("POST", "/gateway/v1/executions", dossier["body"])

    threads = [threading.Thread(target=send, args=("first", first)), threading.Thread(target=send, args=("second", second))]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(60)

    # Un seul des deux occupe le compte ; l'autre est refusé sans rien réserver.
    outcomes = sorted((answer.status_code, answer.json().get("error")) for answer in answers.values())
    assert outcomes == [(200, None), (409, "GW_EXECUTION_PENDING")]
    winner, loser = (first, second) if answers["first"].status_code == 200 else (second, first)
    assert len(signed_digests(s)) == 1

    s.anvil.mine()
    s.gateway.wait_for_state(winner["intentHash"], "CONFIRMED")
    s.anvil.set_automine(True)
    retried = s.gateway.call("POST", "/gateway/v1/executions", loser["body"])
    s.gateway.wait_for_state(loser["intentHash"], "CONFIRMED")

    assert retried.status_code == 200
    assert s.anvil.balance(RECIPIENT) - before == QUARTER_ETH + QUARTER_ETH // 2
    assert s.anvil.nonce(s.account) == 2


def test_same_dossier_sent_twice_at_once_is_executed_once(running):
    s = running
    before = s.anvil.balance(RECIPIENT)
    dossier = s.scenario.dossier(s.config_hash)
    answers = []
    threads = [threading.Thread(target=lambda: answers.append(s.gateway.call("POST", "/gateway/v1/executions", dossier["body"])))
               for _ in range(4)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(60)

    done = s.gateway.wait_for_state(dossier["intentHash"], "CONFIRMED")

    assert [answer.status_code for answer in answers] == [200] * 4
    assert done["attempts"] == 1
    assert s.anvil.balance(RECIPIENT) - before == QUARTER_ETH
    assert s.anvil.nonce(s.account) == 1


@pytest.mark.parametrize(
    "missing, message",
    [("anchor", "GATEWAY_ANCHOR"), ("token", "GATEWAY_ACCESS_TOKEN"), ("hsm_token", "GATEWAY_HSM_ACCESS_TOKEN")],
)
def test_gateway_does_not_start_without_its_anchor_and_tokens(tmp_path, missing, message):
    settings = {"anchor": "ab" * 32, "token": stack.GATEWAY_TOKEN, "hsm_token": stack.HSM_TOKEN}
    settings[missing] = None

    gateway = stack.Gateway(tmp_path, hsm_url="http://127.0.0.1:1", rpc_url="http://127.0.0.1:1", wait=False, **settings)
    exit_code = gateway.wait_for_exit()

    assert exit_code != 0
    assert message in gateway.output()
    assert stack.GATEWAY_TOKEN not in gateway.output() and stack.HSM_TOKEN not in gateway.output()
