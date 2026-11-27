"""Le wallet dans le navigateur (lot 5).

Critère du plan : scénario Playwright à plusieurs navigateurs isolés, sur le jeu de démonstration.

La pile entière tourne (nœud, HSM simulé, passerelle, serveur de workflows), le jeu de
démonstration est en place, et chaque personne agit depuis son propre navigateur : elle importe
son fichier de clé, se connecte, et signe à l'écran.
"""

import json
import re
import time

import pytest
from playwright.sync_api import expect

from browser_support import ETH, Person, create_transaction, open_task, start_world, state_of, stop_world, validate
from custody import envelope, keyfile
from proof import demo, stack
from proof.scenario import QUARTER_ETH, RECIPIENT, Scenario, content_hash, encoded
from proof.webapps import build_apps


@pytest.fixture(scope="module", autouse=True)
def built():
    stack.build_services()
    build_apps()


@pytest.fixture(scope="module")
def world(tmp_path_factory, browser):
    tmp_path = tmp_path_factory.mktemp("wallet")
    scenario = Scenario()
    initial = scenario.initial()
    w = start_world(tmp_path, anchor=content_hash(initial))
    try:
        w.scenario = scenario
        w.demo = demo.seed(w.api_url, stack.BOOTSTRAP_CODE, scenario, initial)
        w.key_files = demo.write_key_files(scenario, tmp_path / "cles")
        w.anvil.fund(w.demo.account, 10 * ETH)
        w.people = {}
        for name in ("bruno", "chloe", "david", "emma", "fanny"):
            person = Person(w, browser, name, w.wallet.url, demo.KEY_PASSWORD)
            person.import_key(w.key_files[name])
            person.login()
            w.people[name] = person
        yield w
    finally:
        stop_world(w)


# --- Le scénario de démonstration ---------------------------------------------------------------------


def test_demo_scenario_from_five_isolated_browsers(world):
    w = world
    before = w.anvil.balance(RECIPIENT)
    bruno, chloe, david, emma, fanny = (w.people[name] for name in ("bruno", "chloe", "david", "emma", "fanny"))

    # bruno crée la transaction : l'écran lui montre exactement ce qu'il signe.
    page = bruno.goto("/nouvelle")
    expect(page.get_by_test_id("balance")).to_have_text("10 ETH")
    page.locator("input[name=to]").fill(RECIPIENT.upper().replace("0X", "0x"))
    page.locator("input[name=amount]").fill("0,25")
    page.get_by_role("button", name="Relire avant de signer").click()
    shown = json.loads(bruno.signed_text())
    assert shown["typ"] == "custody.intent" and shown["signer"] == "bruno"
    assert shown["params"] == {"network": "local", "to": RECIPIENT, "amountWei": str(QUARTER_ETH)}
    assert shown["config"] == w.demo.config_hash
    expect(page.locator("fw-sign-panel")).to_contain_text("0,25 ETH")
    bruno.sign("Signer et créer la transaction")
    expect(page).to_have_url(re.compile(r"/transactions/[0-9a-f]{64}$"))
    intent_hash = page.url.rsplit("/", 1)[1]
    expect(state_of(bruno)).to_have_text("En attente de validation (étape 1/2)")

    # Ce qui a été signé est bien ce qui était affiché : même contenu, donc même empreinte.
    detail = w.demo.api.call("bruno", "GET", f"/api/transactions/{intent_hash}").json()
    signed = envelope.parse(_decode(detail["intent"]))
    assert signed.payload == shown and signed.content_hash == intent_hash

    # Seule chloe a une tâche à l'étape 1.
    expect(david.goto("/taches").get_by_test_id("no-task")).to_be_visible()
    validate(w, "chloe", intent_hash, 1)
    expect(state_of(chloe)).to_have_text("En attente de validation (étape 2/2)")

    validate(w, "david", intent_hash, 2)
    expect(state_of(david)).to_have_text("En attente de validation (étape 2/2)")
    validate(w, "emma", intent_hash, 2)
    expect(state_of(emma)).to_have_text("Validée, prête à envoyer")

    # fanny envoie ; la transaction part sur le nœud.
    page = open_task(fanny, intent_hash)
    page.get_by_role("button", name="Envoyer la transaction").click()
    fanny.sign("Signer l'ordre d'envoi")
    expect(state_of(fanny)).to_have_text("Confirmée")
    expect(page.get_by_test_id("tx-hash")).to_have_text(re.compile(r"0x[0-9a-f]{64}"))

    assert w.anvil.balance(RECIPIENT) - before == QUARTER_ETH
    # Chaque signature affichée a été revérifiée dans le navigateur : intention, trois validations, ordre d'envoi.
    expect(page.get_by_text("✓ signature vérifiée")).to_have_count(5)
    # L'historique de bruno montre la transaction confirmée.
    history = bruno.goto("/historique")
    row = history.locator("tr", has=history.locator(f"a[href$='{intent_hash}']"))
    expect(row.get_by_test_id("state")).to_have_text("Confirmée")
    expect(row).to_contain_text("0,25 ETH")


def _decode(text: str) -> bytes:
    from custody import b64

    return b64.decode(text)


def test_reject_stops_the_transaction(world):
    w = world
    intent_hash = create_transaction(w, "0,1")
    chloe = w.people["chloe"]

    page = open_task(chloe, intent_hash)
    page.locator("input[name=comment]").fill("Bénéficiaire non reconnu")
    page.get_by_role("button", name="Rejeter").click()
    assert json.loads(chloe.signed_text())["decision"] == "reject"
    chloe.sign("Signer le rejet")

    expect(state_of(chloe)).to_have_text("Rejetée")
    expect(page.get_by_text("Rejet, étape 1")).to_be_visible()
    # Plus personne n'a rien à faire sur cette transaction.
    expect(w.people["david"].goto("/taches").locator(f"a[href$='{intent_hash}']")).to_have_count(0)
    expect(w.people["bruno"].goto(f"/transactions/{intent_hash}").get_by_test_id("state")).to_have_text("Rejetée")


def test_creator_cancels(world):
    w = world
    intent_hash = create_transaction(w, "0,2")
    bruno = w.people["bruno"]

    page = bruno.goto(f"/transactions/{intent_hash}")
    page.get_by_role("button", name="Annuler la transaction").click()
    bruno.sign("Signer l'annulation")

    expect(state_of(bruno)).to_have_text("Annulée")
    expect(w.people["chloe"].goto("/taches").locator(f"a[href$='{intent_hash}']")).to_have_count(0)


def test_expired_transaction_is_shown_as_expired(world):
    w = world
    # Une intention qui expire dans trois secondes, déposée par l'API avec la clé de test de bruno.
    intent = w.scenario.intent(w.demo.config_hash, lifetime=3)
    w.demo.api.call("bruno", "POST", "/api/transactions", {"intent": encoded(intent)}).raise_for_status()
    intent_hash = content_hash(intent)
    chloe = w.people["chloe"]
    expect(chloe.goto("/taches").locator(f"a[href$='{intent_hash}']")).to_have_count(1)

    time.sleep(4)

    expect(chloe.page.locator(f"a[href$='{intent_hash}']")).to_have_count(0)
    history = w.people["bruno"].goto("/historique")
    expect(history.locator("tr", has=history.locator(f"a[href$='{intent_hash}']")).get_by_test_id("state")).to_have_text("Expirée")


def test_an_amount_above_the_balance_is_refused_at_send_and_stays_ready(world):
    w = world
    intent_hash = create_transaction(w, "50")
    validate(w, "chloe", intent_hash, 1)
    validate(w, "david", intent_hash, 2)
    validate(w, "emma", intent_hash, 2)
    fanny = w.people["fanny"]
    page = open_task(fanny, intent_hash)
    hsm_journal = len(w.hsm.journal())

    page.get_by_role("button", name="Envoyer la transaction").click()
    fanny.sign("Signer l'ordre d'envoi")

    # La passerelle refuse avant toute signature du HSM ; la transaction reste à envoyer, ou à annuler.
    expect(page.get_by_role("alert")).to_contain_text("GW_INSUFFICIENT_BALANCE")
    expect(state_of(fanny)).to_have_text("Validée, prête à envoyer")
    assert len(w.hsm.journal()) == hsm_journal
    expect(page.get_by_role("button", name="Envoyer la transaction")).to_be_visible()
    bruno = w.people["bruno"]
    bruno.goto(f"/transactions/{intent_hash}").get_by_role("button", name="Annuler la transaction").click()
    bruno.sign("Signer l'annulation")
    expect(state_of(bruno)).to_have_text("Annulée")


# --- Le serveur n'est pas cru sur parole ------------------------------------------------------------------
# Un serveur de workflows malhonnête est joué en réécrivant ses réponses à l'entrée du navigateur.


def _rewrite(page, pattern: str, change) -> None:
    """Fait passer les réponses du serveur à cette adresse par ``change(corps)``."""

    def handle(route):
        response = route.fetch()
        body = response.json()
        change(body)
        route.fulfill(response=response, json=body)

    page.route(pattern, handle)


def test_a_lying_server_cannot_change_what_the_validator_sees_and_signs(world):
    w = world
    small, big = create_transaction(w, "0,1"), create_transaction(w, "5")
    chloe = w.people["chloe"]
    real_big = w.demo.api.call("chloe", "GET", f"/api/transactions/{big}").json()

    # Le serveur maquille le résumé de la grosse transaction : l'écran dit ce que dit l'intention signée.
    def disguise(body):
        body["summary"]["amountWei"] = str(ETH // 10)
        body["summary"]["to"] = "0x" + "11" * 20

    _rewrite(chloe.page, f"**/api/transactions/{big}", disguise)
    page = chloe.goto(f"/transactions/{big}")
    expect(page.get_by_test_id("amount")).to_have_text("5 ETH")
    expect(page.get_by_test_id("to")).to_have_text(RECIPIENT)
    page.get_by_role("button", name="Valider l'étape 1").click()
    expect(page.locator("fw-sign-panel")).to_contain_text("5 ETH")
    expect(page.locator("fw-sign-panel")).to_contain_text(RECIPIENT)
    assert json.loads(chloe.signed_text())["intent"] == big
    page.get_by_role("button", name="Renoncer").click()
    chloe.page.unroute(f"**/api/transactions/{big}")

    # Le serveur rend, à l'adresse de la petite transaction, l'intention de la grosse : rien n'est proposé.
    _rewrite(chloe.page, f"**/api/transactions/{small}", lambda body: body.update(intent=real_big["intent"]))
    page = chloe.goto(f"/transactions/{small}")
    expect(page.get_by_role("alert")).to_contain_text("une autre transaction")
    expect(page.get_by_role("button", name="Valider l'étape 1")).to_have_count(0)
    chloe.page.unroute(f"**/api/transactions/{small}")

    # Le serveur altère l'intention : sa signature ne se vérifie plus, et rien ne peut être signé.
    def borrow_signature(body):
        # L'intention de la petite, présentée avec la signature de la grosse.
        mine, theirs = json.loads(_decode(body["intent"])), json.loads(_decode(real_big["intent"]))
        mine["signatures"] = theirs["signatures"]
        from custody import b64

        body["intent"] = b64.encode(json.dumps(mine, separators=(",", ":")).encode())

    _rewrite(chloe.page, f"**/api/transactions/{small}", borrow_signature)
    page = chloe.goto(f"/transactions/{small}")
    expect(page.get_by_test_id("untrusted")).to_be_visible()
    expect(page.get_by_role("button", name="Valider l'étape 1")).to_have_count(0)
    chloe.page.unroute(f"**/api/transactions/{small}")

    # Rien n'a été signé pendant ces essais : les deux transactions attendent toujours leur première validation.
    for intent_hash in (small, big):
        detail = w.demo.api.call("chloe", "GET", f"/api/transactions/{intent_hash}").json()
        assert detail["validations"] == [] and detail["summary"]["state"] == "AWAITING_VALIDATION"


# --- La clé ---------------------------------------------------------------------------------------------


def test_wrong_password_signs_nothing(world):
    w = world
    bruno = w.people["bruno"]
    before = len(w.demo.api.call("bruno", "GET", "/api/transactions").json())
    page = bruno.goto("/nouvelle")
    page.locator("input[name=to]").fill(RECIPIENT)
    page.locator("input[name=amount]").fill("1")
    page.get_by_role("button", name="Relire avant de signer").click()

    bruno.sign("Signer et créer la transaction", password="un autre mot de passe")

    expect(page.locator("fw-sign-panel [role=alert]")).to_contain_text("Mot de passe incorrect")
    assert len(w.demo.api.call("bruno", "GET", "/api/transactions").json()) == before


def test_invalid_entries_are_refused_before_anything_is_signed(world):
    w = world
    page = w.people["bruno"].goto("/nouvelle")

    page.locator("input[name=to]").fill("0x1234")
    page.locator("input[name=amount]").fill("0,25")
    page.get_by_role("button", name="Relire avant de signer").click()
    expect(page.get_by_role("alert")).to_contain_text("adresse du destinataire")
    page.locator("input[name=to]").fill(RECIPIENT)
    page.locator("input[name=amount]").fill("zéro")
    page.get_by_role("button", name="Relire avant de signer").click()
    expect(page.get_by_role("alert")).to_contain_text("montant")
    expect(page.locator("fw-sign-panel")).to_have_count(0)
    # Un valideur, qui n'est initiateur d'aucun compte, n'a pas de formulaire.
    expect(w.people["chloe"].goto("/nouvelle").get_by_test_id("no-account")).to_be_visible()


def test_each_browser_keeps_its_own_key(world):
    w = world
    key_ids = {}
    for name in ("bruno", "chloe"):
        page = w.people[name].goto("/ma-cle")
        expect(page.locator("fw-my-key")).to_contain_text(name)
        key_ids[name] = page.get_by_test_id("key-id").inner_text()

    assert key_ids["bruno"] == envelope.kid_of(w.scenario.world.pub("bruno")["pub"])
    assert key_ids["chloe"] == envelope.kid_of(w.scenario.world.pub("chloe")["pub"])
    # Ce que le navigateur garde est le fichier chiffré : la clé privée n'y est pas lisible.
    stored = w.people["bruno"].page.evaluate(
        """() => new Promise((resolve) => {
            const open = indexedDB.open('flowwallet');
            open.onsuccess = () => {
                const read = open.result.transaction('identity').objectStore('identity').get('current');
                read.onsuccess = () => resolve(read.result);
            };
        })"""
    )
    assert stored["personId"] == "bruno"
    assert set(json.loads(stored["file"])) == {"typ", "v", "alg", "pub", "kdf", "cipher", "ciphertext"}
    assert w.people["bruno"].page.evaluate("() => Object.keys(sessionStorage)") == ["flowwallet.session"]
    assert w.people["bruno"].page.evaluate("() => Object.keys(localStorage)") == []


def test_first_connection_creates_a_key_exports_it_and_enrols(world, browser, tmp_path):
    w = world
    code = w.demo.api.call("alice", "POST", "/api/invitations", {"personId": "gaston"}).json()["code"]
    gaston = Person(w, browser, "gaston", w.wallet.url, "Mot de passe de Gaston")
    exported = tmp_path / "gaston.keyfile.json"

    key_id = gaston.create_key(code, exported)

    # Le fichier exporté par le navigateur se relit en Python avec le mot de passe, et porte la clé annoncée.
    key = keyfile.open_keyfile(exported.read_bytes(), "Mot de passe de Gaston")
    assert envelope.kid_of(envelope.public_entry(key)["pub"]) == key_id
    # La demande d'enrôlement est arrivée, avec cette clé ; elle n'inscrit rien.
    requests_ = [e for e in w.demo.api.call("alice", "GET", "/api/enrolments").json() if e["personId"] == "gaston"]
    assert [e["keyIds"] for e in requests_] == [[key_id]]
    page = gaston.goto("/connexion")
    page.locator("input[name=password]").fill("Mot de passe de Gaston")
    page.get_by_role("button", name="Se connecter").click()
    expect(page.get_by_role("alert")).to_contain_text("pas encore inscrite")


def test_wallet_is_for_users_and_shows_the_current_configuration(world, browser):
    w = world
    alice = Person(w, browser, "alice", w.wallet.url, demo.KEY_PASSWORD)
    alice.import_key(w.key_files["alice"])
    page = alice.goto("/connexion")
    page.locator("input[name=password]").fill(demo.KEY_PASSWORD)
    page.get_by_role("button", name="Se connecter").click()

    expect(page.get_by_role("alert")).to_contain_text("réservé aux utilisateurs")
    expect(page.locator("footer")).to_contain_text("version 1")
    # Sans session, les pages du wallet renvoient à la connexion.
    expect(alice.goto("/taches")).to_have_url(re.compile(r"/connexion$"))
