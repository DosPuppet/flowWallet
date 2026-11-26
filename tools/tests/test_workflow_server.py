"""Le serveur de workflows, éprouvé de l'extérieur avec toute la pile réelle (lot 4).

Critère du plan : parcours complet par l'API ; aucune dépendance ni jeton menant au HSM.

La pile : nœud anvil, HSM simulé, passerelle, serveur de workflows — quatre processus. Les tests
jouent les personnes du scénario de démonstration : chacune signe ses objets avec sa propre clé,
comme le fera son navigateur.
"""

import time
from pathlib import Path
from types import SimpleNamespace

import pytest

from proof import stack
from proof.scenario import ADMINS, QUARTER_ETH, RECIPIENT, USERS, Scenario, content_hash, encoded

ETH = 10**18
BOOTSTRAP = f"Bootstrap {stack.BOOTSTRAP_CODE}"


@pytest.fixture(scope="module", autouse=True)
def built_jars():
    stack.build_services()


class People:
    """Les personnes du scénario, face au serveur : connexion et objets signés."""

    def __init__(self, server: stack.WorkflowServer, scenario: Scenario):
        self.server, self.scenario = server, scenario
        self.tokens = {}

    def login(self, who: str) -> str:
        challenge = self.server.call("POST", "/api/auth/challenge").json()
        answer = self.server.call("POST", "/api/auth/login", {"login": encoded(self.scenario.login(who, challenge["aud"], challenge["challenge"]))})
        assert answer.status_code == 200, answer.text
        self.tokens[who] = answer.json()["token"]
        return self.tokens[who]

    def call(self, who: str, method: str, path: str, body: dict | None = None):
        if who not in self.tokens:
            self.login(who)
        return self.server.call(method, path, body, token=self.tokens[who])

    def tasks(self, who: str) -> list:
        return self.call(who, "GET", "/api/tasks").json()

    # --- Gestes du wallet ---------------------------------------------------------------------

    def create(self, config_hash: str, creator: str = "bruno", **options) -> bytes:
        intent = self.scenario.intent(config_hash, creator=creator, **options)
        answer = self.call(creator, "POST", "/api/transactions", {"intent": encoded(intent)})
        assert answer.status_code == 200, answer.text
        return intent

    def validate(self, who: str, intent: bytes, step: int, previous: list, decision: str = "approve"):
        validation = self.scenario.validation(who, intent, step, previous, decision)
        return validation, self.call(who, "POST", f"/api/transactions/{content_hash(intent)}/validations", {"validation": encoded(validation)})

    def state(self, intent: bytes, who: str = "bruno") -> dict:
        return self.call(who, "GET", f"/api/transactions/{content_hash(intent)}").json()["summary"]


@pytest.fixture(scope="module")
def world(tmp_path_factory):
    """La pile complète, initialisée par l'API jusqu'à la configuration de démonstration publiée."""
    tmp_path = tmp_path_factory.mktemp("pile")
    scenario = Scenario()
    anvil = stack.Anvil(tmp_path)
    hsm = stack.Hsm(tmp_path)
    initial = scenario.initial()
    gateway = stack.Gateway(tmp_path, anchor=content_hash(initial), hsm_url=hsm.url, rpc_url=anvil.url)
    server = stack.WorkflowServer(tmp_path, gateway_url=gateway.url)
    people = People(server, scenario)
    w = SimpleNamespace(scenario=scenario, anvil=anvil, hsm=hsm, gateway=gateway, server=server, people=people,
                        initial=initial, anchor=content_hash(initial), steps={})
    try:
        _initialise(w)
        yield w
    finally:
        server.stop()
        gateway.stop()
        hsm.stop()
        anvil.stop()


def _initialise(w) -> None:
    """Initialisation, enrôlements et première version publiée : la partie « concepteur » du parcours."""
    server, people, scenario = w.server, w.people, w.scenario
    w.steps["empty"] = server.call("GET", "/api/bootstrap").json()

    # Les deux administrateurs déposent leur clé avec le code d'initialisation.
    for admin in ADMINS:
        assert server.call("POST", "/api/enrolments", {"enrolment": encoded(scenario.enrolment(admin, stack.BOOTSTRAP_CODE))}).status_code == 200
    w.steps["admin_enrolments"] = server.call("GET", "/api/enrolments", authorization=BOOTSTRAP).json()
    w.steps["bootstrap_without_code"] = server.call("POST", "/api/bootstrap", {"config": encoded(w.initial)})

    # La version initiale est proposée ; la passerelle, qui en a l'empreinte pour ancre, l'accepte.
    w.steps["bootstrap"] = server.call("POST", "/api/bootstrap", {"config": encoded(w.initial)}, authorization=BOOTSTRAP).json()

    # alice invite les utilisateurs, qui déposent chacun leur clé.
    for user in USERS:
        code = people.call("alice", "POST", "/api/invitations", {"personId": user}).json()["code"]
        answer = server.call("POST", "/api/enrolments", {"enrolment": encoded(scenario.enrolment(user, code))})
        assert answer.status_code == 200, answer.text
        w.steps.setdefault("codes", {})[user] = code

    # alice prépare la version 1 : une clé du HSM pour le compte, puis le brouillon.
    key = people.call("alice", "POST", "/api/config/keys").json()
    w.key_ref, w.account = key["keyRef"], key["address"]
    content = scenario.demo_content(w.anchor, w.key_ref, w.account)
    draft = people.call("alice", "POST", "/api/config/drafts", {"content": {"note": "version de démonstration", "accounts": 1}}).json()
    w.draft_id = draft["id"]
    w.steps["draft"] = draft

    # Elle fige le brouillon en présentant la version qu'elle a signée.
    version = scenario.world.sign(content)
    w.config_hash = content_hash(version)
    w.steps["frozen"] = people.call("alice", "POST", f"/api/config/drafts/{w.draft_id}/freeze", {"config": encoded(version)}).json()
    w.steps["albert_tasks"] = people.tasks("albert")

    # Les deux administrateurs approuvent : au quorum, la version part à la passerelle.
    first = people.call("alice", "POST", f"/api/config/drafts/{w.draft_id}/approvals", {"approval": encoded(scenario.approval("alice", w.config_hash, 1))})
    w.steps["after_first_approval"] = first.json()
    second = people.call("albert", "POST", f"/api/config/drafts/{w.draft_id}/approvals", {"approval": encoded(scenario.approval("albert", w.config_hash, 1))})
    assert second.status_code == 200, second.text
    w.steps["published"] = second.json()
    w.anvil.fund(w.account, 10 * ETH)


# --- Initialisation, enrôlement, configuration --------------------------------------------------


def test_bootstrap_goes_through_the_gateway_anchor(world):
    w = world
    assert w.steps["empty"] == {"state": "EMPTY", "anchor": None, "gatewayError": None}
    assert (w.steps["bootstrap_without_code"].status_code, w.steps["bootstrap_without_code"].json()) == (401, {"error": "API_BOOTSTRAP_CODE"})
    assert w.steps["bootstrap"] == {"state": "INITIALIZED", "anchor": w.anchor, "gatewayError": None}
    again = w.server.call("POST", "/api/bootstrap", {"config": encoded(w.initial)}, authorization=BOOTSTRAP)
    assert (again.status_code, again.json()) == (409, {"error": "API_ALREADY_INITIALIZED"})


def test_enrolment_brings_public_keys_and_nothing_else(world):
    w = world
    enrolled = {entry["personId"]: entry["keys"] for entry in w.steps["admin_enrolments"]}
    assert enrolled == {admin: [w.scenario.world.pub(admin)] for admin in ADMINS}

    # Un code d'invitation ne sert qu'une fois, et pour la personne invitée.
    reused = w.server.call("POST", "/api/enrolments", {"enrolment": encoded(w.scenario.enrolment("bruno", w.steps["codes"]["bruno"]))})
    code = w.people.call("alice", "POST", "/api/invitations", {"personId": "chloe"}).json()["code"]
    for_another = w.server.call("POST", "/api/enrolments", {"enrolment": encoded(w.scenario.enrolment("emma", code))})
    # La demande doit être signée par la clé qu'elle présente.
    forged = w.scenario.world.sign({**_content(w.scenario.enrolment("chloe", code))}, "mallory")
    not_proved = w.server.call("POST", "/api/enrolments", {"enrolment": encoded(forged)})

    assert (reused.status_code, reused.json()) == (422, {"error": "API_INVITATION_INVALID"})
    assert (for_another.status_code, for_another.json()) == (422, {"error": "API_INVITATION_INVALID"})
    assert (not_proved.status_code, not_proved.json()) == (422, {"error": "ENV_KEY_UNKNOWN"})
    # Après l'initialisation, le code d'initialisation n'ouvre plus rien.
    assert w.server.call("GET", "/api/enrolments", authorization=BOOTSTRAP).status_code == 401
    assert len(w.people.call("alice", "GET", "/api/enrolments").json()) == len(ADMINS) + len(USERS)


def _content(envelope: bytes) -> dict:
    import json

    from custody import b64

    return json.loads(b64.decode(json.loads(envelope)["payload"]))


def test_draft_is_frozen_approved_by_the_quorum_then_published_by_the_gateway(world):
    w = world
    assert w.steps["draft"]["status"] == "EDITING"
    assert w.steps["draft"]["content"] == {"note": "version de démonstration", "accounts": 1}
    assert (w.steps["frozen"]["status"], w.steps["frozen"]["hash"], w.steps["frozen"]["seq"]) == ("FROZEN", w.config_hash, 1)
    assert w.steps["albert_tasks"] == [{"kind": "APPROVE", "intentHash": None, "step": None, "draftId": w.draft_id}]
    assert w.steps["after_first_approval"]["status"] == "FROZEN"  # une approbation sur deux
    assert w.steps["published"]["status"] == "PUBLISHED"
    assert [approval["signer"] for approval in w.steps["published"]["approvals"]] == ["albert", "alice"]
    assert w.people.tasks("albert") == []

    # La passerelle tient la même version pour courante, et la donne sans jeton aux applications.
    head = w.gateway.call("GET", "/gateway/v1/config/head", token=None).json()
    assert (head["seq"], head["hash"]) == (1, w.config_hash)
    local = w.people.call("alice", "GET", "/api/config").json()
    assert local["anchor"] == w.anchor and [v["hash"] for v in local["versions"]] == [w.anchor, w.config_hash]
    # Un brouillon publié ne se modifie plus.
    assert w.people.call("alice", "PUT", f"/api/config/drafts/{w.draft_id}", {"content": {}}).json() == {"error": "API_DRAFT_STATE"}


def test_version_signed_by_someone_else_or_breaking_a_rule_cannot_be_frozen(world):
    w = world
    draft = w.people.call("albert", "POST", "/api/config/drafts", {"content": {}}).json()["id"]
    # alice a signé cette version ; c'est albert qui la présente.
    by_alice = w.scenario.world.sign(w.scenario.demo_content(w.config_hash, w.key_ref, w.account, seq=2))
    # albert signe une version où un administrateur entre dans un groupe.
    content = w.scenario.demo_content(w.config_hash, w.key_ref, w.account, seq=2, signer="albert")
    content["groups"][3]["members"].append("alice")
    breaking = w.scenario.world.sign(content)

    mismatch = w.people.call("albert", "POST", f"/api/config/drafts/{draft}/freeze", {"config": encoded(by_alice)})
    refused = w.people.call("albert", "POST", f"/api/config/drafts/{draft}/freeze", {"config": encoded(breaking)})

    assert (mismatch.status_code, mismatch.json()) == (403, {"error": "API_SIGNER_MISMATCH"})
    assert (refused.status_code, refused.json()) == (422, {"error": "CFG_ADMIN_IN_GROUP"})
    assert w.people.call("albert", "GET", f"/api/config/drafts/{draft}").json()["status"] == "EDITING"


# --- Connexion et rôles ---------------------------------------------------------------------------


def test_login_is_a_signed_challenge_used_once(world):
    w = world
    challenge = w.server.call("POST", "/api/auth/challenge").json()
    login = w.scenario.login("bruno", challenge["aud"], challenge["challenge"])

    first = w.server.call("POST", "/api/auth/login", {"login": encoded(login)})
    replayed = w.server.call("POST", "/api/auth/login", {"login": encoded(login)})
    other_audience = w.server.call("POST", "/api/auth/login", {"login": encoded(w.scenario.login("bruno", "http://ailleurs", w.server.call("POST", "/api/auth/challenge").json()["challenge"]))})
    made_up = w.server.call("POST", "/api/auth/login", {"login": encoded(w.scenario.login("bruno", challenge["aud"], "AAAA"))})
    outsider = w.server.call("POST", "/api/auth/login", {"login": encoded(w.scenario.login("mallory", challenge["aud"], w.server.call("POST", "/api/auth/challenge").json()["challenge"]))})
    stolen_name = w.scenario.world.sign(_content(w.scenario.login("bruno", challenge["aud"], w.server.call("POST", "/api/auth/challenge").json()["challenge"])), "mallory")
    impersonation = w.server.call("POST", "/api/auth/login", {"login": encoded(stolen_name)})

    assert first.status_code == 200 and first.json()["role"] == "USER" and first.json()["signer"] == "bruno"
    assert w.server.call("GET", "/api/auth/me", token=first.json()["token"]).json() == {"signer": "bruno", "role": "USER"}
    assert (replayed.status_code, replayed.json()) == (422, {"error": "API_CHALLENGE_INVALID"})
    assert other_audience.json() == {"error": "API_LOGIN_AUDIENCE"}
    assert made_up.json() == {"error": "API_CHALLENGE_INVALID"}
    assert outsider.json() == {"error": "API_PERSON_UNKNOWN"}
    assert impersonation.json() == {"error": "ENV_KEY_UNKNOWN"}
    # Déconnexion : le jeton ne vaut plus rien.
    w.server.call("POST", "/api/auth/logout", token=first.json()["token"])
    assert w.server.call("GET", "/api/auth/me", token=first.json()["token"]).status_code == 401


def test_roles_and_sessions_are_enforced(world):
    w = world
    intent = w.scenario.intent(w.config_hash)

    without_session = w.server.call("POST", "/api/transactions", {"intent": encoded(intent)})
    admin_creates = w.people.call("alice", "POST", "/api/transactions", {"intent": encoded(intent)})
    user_drafts = w.people.call("bruno", "POST", "/api/config/drafts", {"content": {}})
    user_keys = w.people.call("bruno", "POST", "/api/config/keys")
    # chloe présente, sous sa session, une intention signée par bruno.
    relayed = w.people.call("chloe", "POST", "/api/transactions", {"intent": encoded(intent)})

    assert (without_session.status_code, without_session.json()) == (401, {"error": "API_UNAUTHORIZED"})
    assert (admin_creates.status_code, admin_creates.json()) == (403, {"error": "API_FORBIDDEN"})
    assert (user_drafts.status_code, user_keys.status_code) == (403, 403)
    assert (relayed.status_code, relayed.json()) == (403, {"error": "API_SIGNER_MISMATCH"})
    assert w.server.call("GET", "/api/tasks").status_code == 401


# --- Transactions -----------------------------------------------------------------------------------


def test_full_journey_from_intent_to_confirmed_transfer(world):
    w, people = world, world.people
    before = w.anvil.balance(RECIPIENT)

    intent = people.create(w.config_hash)
    intent_hash = content_hash(intent)
    assert people.state(intent)["state"] == "AWAITING_VALIDATION" and people.state(intent)["step"] == 1
    assert {"kind": "VALIDATE", "intentHash": intent_hash, "step": 1, "draftId": None} in people.tasks("chloe")
    assert all(task["intentHash"] != intent_hash for who in ("bruno", "david", "fanny") for task in people.tasks(who))

    by_chloe, answer = people.validate("chloe", intent, 1, [])
    assert answer.status_code == 200 and answer.json()["step"] == 2
    assert all(task["intentHash"] != intent_hash for task in people.tasks("chloe"))
    assert {"kind": "VALIDATE", "intentHash": intent_hash, "step": 2, "draftId": None} in people.tasks("emma")

    by_david, answer = people.validate("david", intent, 2, [by_chloe])
    assert answer.json()["state"] == "AWAITING_VALIDATION"
    by_emma, answer = people.validate("emma", intent, 2, [by_chloe])
    assert answer.json()["state"] == "READY_TO_SEND"
    assert {"kind": "SEND", "intentHash": intent_hash, "step": None, "draftId": None} in people.tasks("fanny")

    order = w.scenario.send_order("fanny", intent, [by_david, by_emma])
    sent = people.call("fanny", "POST", f"/api/transactions/{intent_hash}/send-order", {"sendOrder": encoded(order)})
    assert sent.status_code == 200, sent.text
    assert sent.json()["state"] in ("SENDING", "SENT", "CONFIRMED")

    deadline = time.monotonic() + 30
    while people.state(intent)["state"] != "CONFIRMED" and time.monotonic() < deadline:
        time.sleep(0.2)
    final = people.call("bruno", "GET", f"/api/transactions/{intent_hash}").json()

    assert final["summary"]["state"] == "CONFIRMED"
    assert w.anvil.balance(RECIPIENT) - before == QUARTER_ETH
    assert w.anvil.rpc("eth_getTransactionReceipt", final["summary"]["txHash"])["from"] == w.account
    # Le serveur rend les objets signés tels qu'il les a reçus : le navigateur peut tout revérifier.
    assert final["intent"] == encoded(intent)
    assert final["validations"] == [encoded(by_chloe), encoded(by_david), encoded(by_emma)]
    assert final["sendOrder"] == encoded(order)
    assert people.tasks("fanny") == [task for task in people.tasks("fanny") if task["intentHash"] != intent_hash]
    events = [(entry["actor"], entry["event"], entry["code"]) for entry in people.call("alice", "GET", "/api/audit").json() if entry["subject"] == intent_hash]
    assert events == [("chloe", "VALIDATION", "OK"), ("david", "VALIDATION", "OK"), ("emma", "VALIDATION", "OK"), ("fanny", "ENVOI", "OK")]
    assert people.call("bruno", "GET", f"/api/accounts/{w.account}/balance?network=local").json()["balanceWei"] == str(w.anvil.balance(w.account))


def test_rules_are_applied_object_by_object(world):
    w, people = world, world.people
    intent = people.create(w.config_hash)
    intent_hash = content_hash(intent)

    # Étape 2 avant l'étape 1 ; valideur hors du groupe ; créateur qui valide ; validation relayée par un autre.
    _, too_early = people.validate("david", intent, 2, [])
    _, wrong_group = people.validate("david", intent, 1, [])
    _, creator = people.validate("bruno", intent, 1, [])
    by_chloe = w.scenario.validation("chloe", intent, 1, [])
    relayed = people.call("david", "POST", f"/api/transactions/{intent_hash}/validations", {"validation": encoded(by_chloe)})
    # Ordre d'envoi avant la fin des validations.
    early_order = people.call("fanny", "POST", f"/api/transactions/{intent_hash}/send-order", {"sendOrder": encoded(w.scenario.send_order("fanny", intent, [by_chloe]))})

    assert too_early.json() == {"error": "TX_STEP_NOT_CURRENT"}
    assert wrong_group.json() == {"error": "TX_VALIDATOR_NOT_IN_GROUP"}
    assert creator.json() == {"error": "TX_VALIDATOR_NOT_IN_GROUP"}
    assert (relayed.status_code, relayed.json()) == (403, {"error": "API_SIGNER_MISMATCH"})
    assert (early_order.status_code, early_order.json()) == (409, {"error": "API_TRANSACTION_STATE"})
    assert people.state(intent)["state"] == "AWAITING_VALIDATION" and people.state(intent)["step"] == 1
    refusals = [entry["code"] for entry in people.call("alice", "GET", "/api/audit").json() if entry["subject"] == intent_hash]
    assert refusals == ["TX_STEP_NOT_CURRENT", "TX_VALIDATOR_NOT_IN_GROUP", "TX_VALIDATOR_NOT_IN_GROUP", "API_SIGNER_MISMATCH", "API_TRANSACTION_STATE"]


def test_signed_reject_stops_the_transaction(world):
    w, people = world, world.people
    intent = people.create(w.config_hash)
    by_chloe, _ = people.validate("chloe", intent, 1, [])

    rejection, answer = people.validate("david", intent, 2, [by_chloe], decision="reject")
    _, after = people.validate("emma", intent, 2, [by_chloe])

    assert answer.json()["state"] == "REJECTED"
    assert (after.status_code, after.json()) == (409, {"error": "API_TRANSACTION_STATE"})
    detail = people.call("bruno", "GET", f"/api/transactions/{content_hash(intent)}").json()
    assert detail["validations"] == [encoded(by_chloe), encoded(rejection)]
    assert all(task["intentHash"] != content_hash(intent) for task in people.tasks("emma"))


def test_creator_cancels_with_a_signed_object(world):
    w, people = world, world.people
    intent = people.create(w.config_hash)
    intent_hash = content_hash(intent)

    by_other = people.call("chloe", "POST", f"/api/transactions/{intent_hash}/cancellation", {"cancellation": encoded(w.scenario.cancellation("chloe", intent))})
    cancelled = people.call("bruno", "POST", f"/api/transactions/{intent_hash}/cancellation", {"cancellation": encoded(w.scenario.cancellation("bruno", intent))})
    _, after = people.validate("chloe", intent, 1, [])

    assert by_other.json() == {"error": "TX_CANCEL_NOT_CREATOR"}
    assert cancelled.json()["state"] == "CANCELLED"
    assert (after.status_code, after.json()) == (409, {"error": "API_TRANSACTION_STATE"})
    assert people.call("bruno", "GET", f"/api/transactions/{intent_hash}").json()["cancellation"] is not None


def test_transaction_expires_with_its_intent(world):
    w, people = world, world.people
    intent = people.create(w.config_hash, lifetime=3)
    assert people.state(intent)["state"] == "AWAITING_VALIDATION"

    time.sleep(4)
    _, late = people.validate("chloe", intent, 1, [])

    assert people.state(intent)["state"] == "EXPIRED"
    assert (late.status_code, late.json()) == (409, {"error": "API_TRANSACTION_STATE"})


def test_same_intent_is_recorded_once(world):
    w, people = world, world.people
    intent = people.create(w.config_hash)

    again = people.call("bruno", "POST", "/api/transactions", {"intent": encoded(intent)})

    assert (again.status_code, again.json()) == (409, {"error": "API_TRANSACTION_EXISTS"})
    assert sum(1 for tx in people.call("bruno", "GET", "/api/transactions").json() if tx["intentHash"] == content_hash(intent)) == 1


# --- Les deux applications web sont servies depuis d'autres origines -----------------------------


def test_only_the_two_applications_may_call_from_a_browser(world):
    w = world
    import requests

    def preflight(url, origin):
        return requests.options(url, headers={
            "Origin": origin, "Access-Control-Request-Method": "POST",
            "Access-Control-Request-Headers": "authorization,content-type"}, timeout=10)

    wallet = preflight(f"{w.server.url}/api/transactions", "http://localhost:4200")
    designer = preflight(f"{w.server.url}/api/config/drafts", "http://localhost:4201")
    elsewhere = preflight(f"{w.server.url}/api/transactions", "http://ailleurs.example")
    head = requests.get(f"{w.gateway.url}/gateway/v1/config/head", headers={"Origin": "http://localhost:4200"}, timeout=10)
    head_elsewhere = requests.get(f"{w.gateway.url}/gateway/v1/config/head", headers={"Origin": "http://ailleurs.example"}, timeout=10)

    assert wallet.status_code == 200 and wallet.headers["Access-Control-Allow-Origin"] == "http://localhost:4200"
    assert designer.status_code == 200 and designer.headers["Access-Control-Allow-Origin"] == "http://localhost:4201"
    assert elsewhere.status_code == 403 and "Access-Control-Allow-Origin" not in elsewhere.headers
    # La version courante se lit directement auprès de la passerelle, depuis les applications seulement.
    assert head.status_code == 200 and head.headers["Access-Control-Allow-Origin"] == "http://localhost:4200"
    assert "Access-Control-Allow-Origin" not in head_elsewhere.headers


# --- Aucune dépendance ni jeton menant au HSM -------------------------------------------------------


def test_workflow_server_has_no_path_to_the_hsm(world):
    w = world
    sources = Path(stack.BACKEND, "workflow-server", "src", "main")
    code = "\n".join(path.read_text(encoding="utf-8") for path in sources.rglob("*.java"))
    settings = (sources / "resources" / "application.properties").read_text(encoding="utf-8")

    # Ni le contrat du HSM, ni la couche blockchain, ni un réglage qui mène au HSM.
    assert "io.flowwallet.hsm" not in code and "io.flowwallet.chain" not in code and "web3j" not in code
    assert [line for line in settings.splitlines() if "hsm" in line.lower() and not line.startswith("#")] == []
    # Le processus a tourné sans aucun secret du HSM dans son environnement, et son jeton n'ouvre pas le HSM.
    assert stack.HSM_TOKEN not in w.server.output() and stack.HSM_MASTER_KEY not in w.server.output()
    import requests

    with_gateway_token = requests.post(f"{w.hsm.url}/hsm/v1/keys", headers={"Authorization": f"Bearer {stack.GATEWAY_TOKEN}"}, timeout=10)
    assert with_gateway_token.status_code == 401


@pytest.mark.parametrize(
    "missing, message",
    [("gateway_token", "WORKFLOW_GATEWAY_ACCESS_TOKEN"), ("bootstrap_code", "WORKFLOW_BOOTSTRAP_CODE")],
)
def test_server_does_not_start_without_its_settings(tmp_path, missing, message):
    settings = {"gateway_token": stack.GATEWAY_TOKEN, "bootstrap_code": stack.BOOTSTRAP_CODE}
    settings[missing] = None

    server = stack.WorkflowServer(tmp_path, gateway_url="http://127.0.0.1:1", wait=False, **settings)
    exit_code = server.wait_for_exit()

    assert exit_code != 0
    assert message in server.output()


def test_initial_version_stays_proposed_until_the_gateway_has_its_anchor(tmp_path):
    scenario = Scenario()
    initial = scenario.initial()
    anvil, hsm = stack.Anvil(tmp_path), stack.Hsm(tmp_path)
    # La passerelle est réglée sur une autre ancre que la version qu'on va proposer.
    gateway = stack.Gateway(tmp_path, anchor="ab" * 32, hsm_url=hsm.url, rpc_url=anvil.url)
    server = stack.WorkflowServer(tmp_path, gateway_url=gateway.url)
    try:
        proposed = server.call("POST", "/api/bootstrap", {"config": encoded(initial)}, authorization=BOOTSTRAP).json()
        challenge = server.call("POST", "/api/auth/challenge").json()
        login = server.call("POST", "/api/auth/login", {"login": encoded(scenario.login("alice", challenge["aud"], challenge["challenge"]))})

        assert proposed == {"state": "PROPOSED", "anchor": content_hash(initial), "gatewayError": "CFG_ANCHOR_MISMATCH"}
        assert server.call("GET", "/api/bootstrap").json() == proposed
        # Tant que la passerelle n'a pas accepté la version initiale, personne ne peut se connecter.
        assert (login.status_code, login.json()) == (409, {"error": "API_NOT_INITIALIZED"})
    finally:
        server.stop()
        gateway.stop()
        hsm.stop()
        anvil.stop()
