"""Le concepteur dans le navigateur (lot 6).

Critère du plan : un workflow créé et approuvé à l'écran s'applique dans le wallet (Playwright,
sept personnes).

Rien n'est préparé par l'API : la pile démarre vide, sans passerelle. Sept personnes, chacune dans
son navigateur, créent leur clé à l'écran. alice signe la version initiale, dont l'empreinte est
inscrite comme ancre de la passerelle ; elle invite les utilisateurs, compose le workflow dans
l'éditeur, le fige ; albert et elle l'approuvent. Les cinq utilisateurs déroulent ensuite une
transaction dans le wallet.

Les tests de ce module se suivent : chacun part de l'état laissé par le précédent, comme les
étapes d'une même mise en service.
"""

import json
import re

import pytest
import requests
from playwright.sync_api import expect

from browser_support import ETH, Person, create_transaction, open_task, start_gateway, start_world, state_of, stop_world, validate
from custody import envelope, keyfile
from proof import stack
from proof.scenario import QUARTER_ETH, RECIPIENT
from proof.webapps import build_apps

ADMINS = ("alice", "albert")
USERS = ("bruno", "chloe", "david", "emma", "fanny")
GROUPS = {
    "grp-a": ("Initiateurs", ["bruno"]),
    "grp-b": ("Contrôle", ["chloe"]),
    "grp-c": ("Direction", ["david", "emma"]),
    "grp-send": ("Envoi", ["fanny"]),
}
WORKFLOW_LINE = "grp-a×1 → grp-b×1 → grp-c×2 → grp-send"


@pytest.fixture(scope="module", autouse=True)
def built():
    stack.build_services()
    build_apps()


@pytest.fixture(scope="module")
def world(tmp_path_factory, browser):
    tmp_path = tmp_path_factory.mktemp("designer")
    # Pas d'ancre : la passerelle ne peut pas démarrer avant que la version initiale soit signée.
    w = start_world(tmp_path, anchor=None)
    try:
        w.exports = tmp_path / "exports"
        w.exports.mkdir()
        w.admins = {name: Person(w, browser, name, w.designer.url, f"Mot de passe de {name}") for name in ADMINS}
        w.people = {name: Person(w, browser, name, w.wallet.url, f"Mot de passe de {name}") for name in USERS}
        w.key_ids = {}
        yield w
    finally:
        stop_world(w)


def gateway_head(w) -> dict:
    """La version courante, telle que la passerelle la publie."""
    answer = requests.get(w.gateway_url + "/gateway/v1/config/head", timeout=30)
    answer.raise_for_status()
    return answer.json()


def head_content(w) -> dict:
    from custody import b64

    return envelope.parse(b64.decode(gateway_head(w)["envelope"])).payload


def new_draft(admin: Person):
    page = admin.goto("/accueil")
    page.get_by_role("button", name="Nouveau brouillon à partir de la version courante").click()
    expect(page).to_have_url(re.compile(r"/brouillons/\d+$"))
    expect(page.get_by_test_id("draft-status")).to_have_text("En cours de rédaction")
    return page


def freeze(admin: Person) -> dict:
    """Fige le brouillon ouvert ; rend le contenu que l'écran a proposé de signer."""
    admin.page.get_by_role("button", name="Figer et signer").click()
    shown = json.loads(admin.signed_text())
    admin.sign("Signer et figer cette version")
    return shown


def approve(admin: Person) -> None:
    admin.page.get_by_role("button", name="Approuver cette version").click()
    admin.sign("Signer mon approbation")


def publish_by_both(w, shown: dict, changes: list) -> None:
    """alice, qui vient de figer, approuve ; albert relit ce qui change et approuve ; la version est publiée."""
    alice, albert = w.admins["alice"], w.admins["albert"]
    expect(alice.page.get_by_test_id("draft-status")).to_have_text("Figé, en attente d'approbation")
    expect(alice.page.get_by_text("✓ signature de l'auteur vérifiée")).to_be_visible()
    approve(alice)
    expect(alice.page.get_by_test_id("approvals")).to_have_text(re.compile(r"^\s*1 sur 2 : alice\s*$"))

    page = albert.goto("/accueil")
    page.get_by_test_id("to-approve").click()
    expect(page.get_by_text("✓ signature de l'auteur vérifiée")).to_be_visible()
    # albert approuve l'empreinte de ce qu'alice a signé, et l'écran la lui montre.
    draft_hash = page.get_by_test_id("draft-hash").inner_text()
    for change in changes:
        expect(page.get_by_test_id("changes")).to_contain_text(change)
    page.get_by_role("button", name="Approuver cette version").click()
    approval = json.loads(albert.signed_text())
    assert approval["typ"] == "custody.config-approval" and approval["seq"] == shown["seq"]
    assert approval["config"] == draft_hash
    expect(page.locator("fw-sign-panel")).to_contain_text(draft_hash)
    expect(page.locator("fw-sign-panel")).to_contain_text(changes[0])
    albert.sign("Signer mon approbation")
    expect(page.get_by_test_id("draft-status")).to_have_text("Publié")
    expect(page.get_by_test_id("approvals")).to_have_text(re.compile(r"^\s*2 sur 2 : "))
    # alice, restée sur le brouillon, le voit publié sans rien faire.
    expect(alice.page.get_by_test_id("draft-status")).to_have_text("Publié")


# --- Mise en service --------------------------------------------------------------------------------


def test_initialisation_is_signed_on_screen_and_its_hash_is_the_gateway_anchor(world):
    w = world
    alice, albert = w.admins["alice"], w.admins["albert"]
    # Tant que rien n'est initialisé, le concepteur n'offre que l'initialisation.
    expect(alice.goto("/accueil")).to_have_url(re.compile(r"/initialisation$"))
    for admin in (alice, albert):
        w.key_ids[admin.name] = admin.create_key(stack.BOOTSTRAP_CODE, w.exports / f"{admin.name}.keyfile.json")

    page = alice.goto("/initialisation")
    page.locator("input[name=code]").fill("un mauvais code")
    page.get_by_role("button", name="Charger les demandes d'enrôlement").click()
    expect(page.get_by_role("alert")).to_contain_text("Code d'initialisation incorrect")
    page.locator("input[name=code]").fill(stack.BOOTSTRAP_CODE)
    page.get_by_role("button", name="Charger les demandes d'enrôlement").click()
    # alice est cochée d'office ; elle retient albert, après avoir comparé l'identifiant de sa clé.
    expect(page.locator("input[name=admin-alice]")).to_be_checked()
    expect(page.locator("tr", has=page.locator("input[name=admin-albert]"))).to_contain_text(w.key_ids["albert"][:10])
    page.locator("input[name=admin-albert]").check()
    page.locator("input[name=name-alice]").fill("Alice")
    page.locator("input[name=name-albert]").fill("Albert")
    page.get_by_role("button", name="Relire avant de signer").click()
    shown = json.loads(alice.signed_text())
    assert (shown["typ"], shown["seq"], shown["prev"], shown["adminQuorum"]) == ("custody.config", 0, None, 2)
    assert [(admin["id"], admin["name"]) for admin in shown["admins"]] == [("alice", "Alice"), ("albert", "Albert")]
    assert [envelope.kid_of(admin["keys"][0]["pub"]) for admin in shown["admins"]] == [w.key_ids["alice"], w.key_ids["albert"]]
    alice.sign("Signer la version initiale")

    # La passerelle n'est pas encore là : la version reste proposée, et l'écran donne l'ancre à inscrire.
    anchor = page.get_by_test_id("anchor").inner_text()
    assert re.fullmatch(r"[0-9a-f]{64}", anchor)
    expect(page.get_by_test_id("initialized")).to_have_count(0)
    start_gateway(w, anchor)
    w.anchor = anchor
    page.get_by_role("button", name="Proposer de nouveau").click()
    expect(page.get_by_test_id("initialized")).to_be_visible()

    head = gateway_head(w)
    assert (head["seq"], head["hash"]) == (0, anchor)
    assert head_content(w) == shown
    for admin in (alice, albert):
        admin.login()
        expect(admin.page.locator("footer")).to_contain_text("version 0")


def test_users_are_invited_and_create_their_key_in_their_own_browser(world):
    w = world
    alice = w.admins["alice"]
    page = alice.goto("/accueil")
    codes = {}
    for name in USERS:
        page.locator("input[name=invitee]").fill(name)
        page.get_by_role("button", name="Créer une invitation").click()
        codes[name] = page.get_by_test_id(f"invitation-{name}").inner_text()
    assert len(set(codes.values())) == len(USERS)

    # Une invitation ne vaut que pour la personne nommée.
    bruno = w.people["bruno"]
    form = bruno.goto("/premiere-connexion")
    form.locator("input[name=personId]").fill("bruno")
    form.locator("input[name=invitation]").fill(codes["chloe"])
    form.locator("input[name=password]").fill(bruno.password)
    form.locator("input[name=confirmation]").fill(bruno.password)
    form.get_by_role("button", name="Créer ma clé").click()
    with form.expect_download():
        form.get_by_role("link", name="Télécharger mon fichier de clé").click()
    form.get_by_role("button", name="J'ai conservé mon fichier").click()
    expect(form.get_by_role("alert")).to_contain_text("Code d'invitation inconnu")
    # La clé est déjà rangée : il suffit de redonner le bon code.
    form.locator("input[name=invitationRetry]").fill(codes["bruno"])
    form.locator("input[name=passwordRetry]").fill(bruno.password)
    form.get_by_role("button", name="Déposer ma demande").click()
    expect(form.get_by_text("Votre demande d'enrôlement est déposée")).to_be_visible()
    w.key_ids["bruno"] = bruno.goto("/ma-cle").get_by_test_id("key-id").inner_text()

    for name in USERS[1:]:
        w.key_ids[name] = w.people[name].create_key(codes[name], w.exports / f"{name}.keyfile.json")
    assert len(set(w.key_ids.values())) == 7

    # Les demandes arrivent chez l'administrateur ; elles n'inscrivent personne.
    for name in USERS:
        expect(page.locator("tr", has_text=name)).to_contain_text(w.key_ids[name][:16])
    assert head_content(w)["users"] == []
    login = w.people["chloe"].goto("/connexion")
    login.locator("input[name=password]").fill(w.people["chloe"].password)
    login.get_by_role("button", name="Se connecter").click()
    expect(login.get_by_role("alert")).to_contain_text("pas encore inscrite")


def test_workflow_is_composed_in_the_step_editor_then_approved_by_both_admins(world):
    w = world
    alice = w.admins["alice"]
    page = new_draft(alice)

    # Personnes : chaque demande montre l'identifiant de la clé, à comparer avant d'inscrire.
    for name in USERS:
        row = page.get_by_test_id(f"enrolment-{name}")
        expect(row).to_contain_text(w.key_ids[name][:16])
        row.locator(f"input[name=enrolment-name-{name}]").fill(name.capitalize())
        row.get_by_role("button", name="Inscrire comme utilisateur").click()
        expect(page.get_by_test_id(f"user-{name}")).to_be_visible()
    expect(page.get_by_text("Aucune demande en attente.")).to_be_visible()

    # Groupes.
    for group, (label, members) in GROUPS.items():
        page.locator("input[name=groupId]").fill(group)
        page.locator("input[name=groupName]").fill(label)
        page.get_by_role("button", name="Ajouter le groupe").click()
        for member in members:
            page.locator(f"input[name='member-{group}-{member}']").check()

    # Réseau et compte : la clé du compte est créée dans le HSM, l'écran en montre l'adresse.
    page.get_by_role("button", name="Ajouter le réseau local").click()
    page.locator("input[name=accountId]").fill("acc-main")
    page.locator("input[name=accountName]").fill("Compte principal")
    page.get_by_role("button", name="Créer le compte").click()
    w.account = page.get_by_test_id("account-acc-main").get_by_test_id("account-address").inner_text()
    assert re.fullmatch(r"0x[0-9a-f]{40}", w.account)

    # Workflow : les étapes sont posées dans le désordre, au bouton et par glisser-déposer depuis la
    # palette des groupes, puis remises en ordre dans le schéma.
    page.locator("input[name=workflowId]").fill("wf-main")
    page.locator("input[name=workflowName]").fill("Transfert du compte principal")
    page.locator("select[name=workflowAccount]").select_option("acc-main")
    page.locator("select[name=workflowInitiator]").select_option("grp-a")
    page.locator("select[name=workflowSender]").select_option("grp-send")
    page.get_by_role("button", name="Ajouter le workflow").click()
    editor = page.get_by_test_id("workflow-wf-main")
    expect(editor.get_by_test_id("brick-chain")).to_contain_text("Compte principal")
    editor.get_by_role("button", name="Ajouter une étape").click()
    editor.locator("select[name='step-group-wf-main-0']").select_option("grp-c")
    editor.locator("input[name='step-quorum-wf-main-0']").fill("2")
    editor.get_by_test_id("palette-wf-main-grp-a").drag_to(editor.get_by_test_id("slot-1"))
    editor.get_by_test_id("palette-wf-main-grp-b").drag_to(editor.get_by_test_id("slot-2"))
    expect(editor.get_by_test_id("workflow-line")).to_have_text("grp-a×1 → grp-c×2 → grp-a×1 → grp-b×1 → grp-send")
    expect(editor.get_by_test_id("workflow-signatures")).to_contain_text("6 signatures")
    editor.get_by_role("button", name="Retirer l'étape").nth(1).click()
    # L'étape « grp-b » passe en tête par sa poignée ; un aller-retour aux boutons ne change rien.
    editor.get_by_test_id("grip-1").drag_to(editor.get_by_test_id("slot-0"))
    editor.get_by_title("Placer l'étape plus tard").first.click()
    editor.get_by_title("Placer l'étape plus tôt").nth(1).click()
    expect(editor.get_by_test_id("workflow-line")).to_have_text(WORKFLOW_LINE)
    expect(editor.locator("select[name='step-group-wf-main-0']")).to_have_value("grp-b")
    expect(editor.locator("input[name='step-quorum-wf-main-1']")).to_have_value("2")
    expect(editor.get_by_test_id("brick-step-1")).to_contain_text("david")

    # Le brouillon s'enregistre et se retrouve tel quel en rouvrant la page.
    page.get_by_role("button", name="Enregistrer le brouillon").click()
    expect(page.get_by_test_id("saved")).to_be_visible()
    page.reload()
    expect(page.get_by_test_id("workflow-wf-main").get_by_test_id("workflow-line")).to_have_text(WORKFLOW_LINE)

    # Figer : alice signe la version complète, qui suit la version courante.
    shown = freeze(alice)
    assert (shown["seq"], shown["prev"], shown["signer"]) == (1, w.anchor, "alice")
    assert [user["id"] for user in shown["users"]] == list(USERS)
    assert {group["id"]: group["members"] for group in shown["groups"]} == {group: members for group, (_, members) in GROUPS.items()}
    assert shown["workflows"] == [{
        "id": "wf-main", "name": "Transfert du compte principal", "account": "acc-main", "intentKind": "eth.transfer",
        "initiatorGroup": "grp-a", "steps": [{"group": "grp-b", "quorum": 1}, {"group": "grp-c", "quorum": 2}],
        "senderGroup": "grp-send",
    }]
    assert shown["accounts"][0]["address"] == w.account

    # Tant que le quorum n'est pas atteint, rien ne change à la passerelle.
    publish_by_both(w, shown, [
        f"Utilisateur ajouté : bruno (Bruno), clé {w.key_ids['bruno'][:16]}",
        "Groupe ajouté : grp-c (Direction) : david, emma",
        f"Compte ajouté : acc-main — {w.account} (local)",
        f"Workflow ajouté : wf-main, compte acc-main : {WORKFLOW_LINE}",
    ])
    assert gateway_head(w)["seq"] == 1
    assert head_content(w) == shown
    expect(alice.page.locator("footer")).to_contain_text("version 1")


def test_the_workflow_applies_in_the_wallet_for_the_five_users(world):
    w = world
    w.anvil.fund(w.account, 10 * ETH)
    before = w.anvil.balance(RECIPIENT)
    for person in w.people.values():
        person.login()
        expect(person.page.locator("footer")).to_contain_text("version 1")

    intent_hash = create_transaction(w, "0,25")
    expect(state_of(w.people["bruno"])).to_have_text("En attente de validation (étape 1/2)")
    expect(w.people["david"].goto("/taches").get_by_test_id("no-task")).to_be_visible()
    validate(w, "chloe", intent_hash, 1)
    validate(w, "david", intent_hash, 2)
    expect(state_of(w.people["david"])).to_have_text("En attente de validation (étape 2/2)")
    validate(w, "emma", intent_hash, 2)
    expect(state_of(w.people["emma"])).to_have_text("Validée, prête à envoyer")

    fanny = w.people["fanny"]
    page = open_task(fanny, intent_hash)
    page.get_by_role("button", name="Envoyer la transaction").click()
    fanny.sign("Signer l'ordre d'envoi")
    expect(state_of(fanny)).to_have_text("Confirmée")
    assert w.anvil.balance(RECIPIENT) - before == QUARTER_ETH
    # Les signatures faites avec les clés créées à l'écran sont revérifiées par le navigateur de fanny.
    expect(page.get_by_text("✓ signature vérifiée")).to_have_count(5)


# --- Vie de la configuration ------------------------------------------------------------------------


def test_a_new_version_changes_the_workflow_in_the_wallet(world):
    w = world
    alice = w.admins["alice"]
    page = new_draft(alice)
    editor = page.get_by_test_id("workflow-wf-main")
    expect(editor.get_by_test_id("workflow-line")).to_have_text(WORKFLOW_LINE)
    editor.locator("input[name='step-quorum-wf-main-1']").fill("1")
    shown = freeze(alice)
    assert (shown["seq"], shown["prev"]) == (2, gateway_head(w)["hash"])
    assert shown["workflows"][0]["steps"] == [{"group": "grp-b", "quorum": 1}, {"group": "grp-c", "quorum": 1}]
    # albert ne relit pas toute la version : l'écran lui dit ce qui change, et rien d'autre ne change.
    publish_by_both(w, shown, [f"Workflow wf-main, compte acc-main : {WORKFLOW_LINE} devient grp-a×1 → grp-b×1 → grp-c×1 → grp-send"])
    expect(w.admins["albert"].page.get_by_test_id("changes").locator("li")).to_have_count(1)
    # Le workflow modifié se montre aussi en schéma, avant et après.
    change = w.admins["albert"].page.get_by_test_id("workflow-change-wf-main")
    expect(change.get_by_test_id("brick-step-1")).to_have_text([re.compile("2 validations sur 2"), re.compile("1 validation sur 2")])
    expect(change.get_by_test_id("brick-step-1").last).to_have_class(re.compile(r"\bchanged\b"))
    expect(change.locator(".brick.changed")).to_have_count(1)

    # Dans le wallet, une seule validation suffit désormais à l'étape 2.
    before = w.anvil.balance(RECIPIENT)
    intent_hash = create_transaction(w, "0,1")
    validate(w, "chloe", intent_hash, 1)
    validate(w, "david", intent_hash, 2)
    expect(state_of(w.people["david"])).to_have_text("Validée, prête à envoyer")
    expect(w.people["emma"].goto("/taches").locator(f"a[href$='{intent_hash}']")).to_have_count(0)
    fanny = w.people["fanny"]
    page = open_task(fanny, intent_hash)
    page.get_by_role("button", name="Envoyer la transaction").click()
    fanny.sign("Signer l'ordre d'envoi")
    expect(state_of(fanny)).to_have_text("Confirmée")
    assert w.anvil.balance(RECIPIENT) - before == ETH // 10


def test_a_version_the_rules_refuse_is_not_frozen(world):
    w = world
    alice = w.admins["alice"]
    page = new_draft(alice)
    # Le groupe d'envoi disparaît alors que le workflow le cite encore.
    page.get_by_test_id("group-grp-send").get_by_role("button", name="Retirer le groupe").click()
    freeze(alice)

    expect(page.get_by_role("alert")).to_contain_text("CFG_UNKNOWN_REFERENCE")
    expect(page.get_by_test_id("draft-status")).to_have_text("En cours de rédaction")
    assert gateway_head(w)["seq"] == 2
    # Un administrateur ne peut pas non plus se placer dans un groupe : il n'y figure même pas comme choix.
    expect(page.locator("input[name^='member-grp-a-']")).to_have_count(len(USERS))
    expect(page.locator("input[name='member-grp-a-alice']")).to_have_count(0)


def test_one_admin_alone_publishes_nothing(world):
    w = world
    alice, albert = w.admins["alice"], w.admins["albert"]
    page = new_draft(alice)
    page.get_by_test_id("workflow-wf-main").get_by_role("button", name="Retirer le workflow").click()
    # Elle déclare aussi un second réseau, comme il en faudrait un pour un essai sur Sepolia.
    page.get_by_text("Déclarer un autre réseau").click()
    page.locator("input[name=networkId]").fill("sepolia")
    page.locator("input[name=networkName]").fill("Sepolia")
    page.locator("input[name=networkChainId]").fill("11155111")
    page.get_by_role("button", name="Ajouter le réseau", exact=True).click()
    shown = freeze(alice)
    assert [(network["id"], network["chainId"]) for network in shown["networks"]] == [("local", 31337), ("sepolia", 11155111)]
    assert shown["workflows"] == []
    expect(page.get_by_test_id("changes").locator("li")).to_have_text(["Réseau ajouté : sepolia (chaîne 11155111)", "Workflow retiré : wf-main"])
    approve(alice)
    expect(page.get_by_test_id("approvals")).to_have_text(re.compile(r"^\s*1 sur 2 : alice\s*$"))

    # alice ne peut pas approuver deux fois, et sa seule approbation ne publie rien.
    expect(page.get_by_role("button", name="Approuver cette version")).to_have_count(0)
    expect(page.get_by_test_id("draft-status")).to_have_text("Figé, en attente d'approbation")
    assert gateway_head(w)["seq"] == 2
    expect(albert.goto("/accueil").get_by_test_id("to-approve")).to_have_count(1)
    # Le wallet applique toujours la version 2 : bruno peut encore créer une transaction.
    expect(w.people["bruno"].goto("/nouvelle").locator("input[name=to]")).to_be_visible()


def test_a_lying_server_cannot_have_another_version_or_another_key_approved(world, browser):
    """Un serveur de workflows malhonnête est joué en réécrivant ses réponses à l'entrée du navigateur."""
    w = world
    alice, albert = w.admins["alice"], w.admins["albert"]

    def rewrite(page, pattern, change):
        def handle(route):
            response = route.fetch()
            body = response.json()
            change(body)
            route.fulfill(response=response, json=body)

        page.route(pattern, handle)

    # Le brouillon figé du test précédent attend albert. Le serveur lui annonce une autre empreinte :
    # albert signe celle, calculée par son navigateur, de la version qu'il a sous les yeux.
    real_hash = alice.page.get_by_test_id("draft-hash").inner_text()
    rewrite(albert.page, "**/api/config/drafts/*", lambda body: body.update(hash="00" * 32))
    page = albert.goto("/accueil")
    page.get_by_test_id("to-approve").click()
    expect(page.get_by_test_id("draft-hash")).to_have_text(real_hash)
    page.get_by_role("button", name="Approuver cette version").click()
    assert json.loads(albert.signed_text())["config"] == real_hash
    page.get_by_role("button", name="Renoncer").click()
    albert.page.unroute("**/api/config/drafts/*")

    # gaston demande son enrôlement. Le serveur présente sa demande avec la clé de chloe :
    # l'écran d'alice montre l'identifiant de la clé qui a signé la demande, calculé sur place.
    page = alice.goto("/accueil")
    page.locator("input[name=invitee]").fill("gaston")
    page.get_by_role("button", name="Créer une invitation").click()
    code = page.get_by_test_id("invitation-gaston").inner_text()
    gaston = Person(w, browser, "gaston", w.wallet.url, "Mot de passe de gaston")
    gaston_key = gaston.create_key(code, w.exports / "gaston.keyfile.json")

    def swap_key(body):
        chloe = next(entry for entry in body if entry["personId"] == "chloe")
        for entry in body:
            if entry["personId"] == "gaston":
                entry["keys"], entry["keyIds"] = chloe["keys"], chloe["keyIds"]

    rewrite(alice.page, "**/api/enrolments", swap_key)
    page = alice.goto("/accueil")
    row = page.locator("tr", has_text="gaston")
    expect(row).to_contain_text(gaston_key[:16])
    expect(row).not_to_contain_text(w.key_ids["chloe"][:16])
    alice.page.unroute("**/api/enrolments")

    # Le serveur remplace la demande de gaston par une autre, signée d'une clé qui n'est pas celle
    # qu'elle présente : elle n'est pas proposée.
    def break_request(body):
        chloe = next(entry for entry in body if entry["personId"] == "chloe")
        for entry in body:
            if entry["personId"] == "gaston":
                mine, theirs = json.loads(_decode(entry["envelope"])), json.loads(_decode(chloe["envelope"]))
                mine["signatures"] = theirs["signatures"]
                entry["envelope"] = _encode(json.dumps(mine, separators=(",", ":")).encode())

    rewrite(alice.page, "**/api/enrolments", break_request)
    page = alice.goto("/accueil")
    expect(page.locator("tr", has_text="chloe")).to_have_count(1)
    expect(page.locator("tr", has_text="gaston")).to_have_count(0)
    alice.page.unroute("**/api/enrolments")


def _decode(text: str) -> bytes:
    from custody import b64

    return b64.decode(text)


def _encode(data: bytes) -> str:
    from custody import b64

    return b64.encode(data)


def test_versions_and_journal_show_what_happened(world):
    w = world
    alice = w.admins["alice"]
    page = alice.goto("/versions")
    expect(page.get_by_test_id("anchor")).to_have_text(w.anchor)
    expect(page.locator("section[data-testid^='version-']")).to_have_count(3)
    expect(page.get_by_test_id("version-0")).to_contain_text(w.anchor)
    expect(page.get_by_test_id("version-1")).to_contain_text(WORKFLOW_LINE)
    expect(page.get_by_test_id("version-2")).to_contain_text("grp-a×1 → grp-b×1 → grp-c×1 → grp-send")
    expect(page.get_by_test_id("version-2")).to_contain_text(w.account)

    page = alice.goto("/journal")
    rows = page.locator("tbody tr")
    expect(rows.first).to_be_visible()
    assert rows.count() > 20
    # Le refus du test précédent y figure, avec son code.
    expect(page.locator("tr", has_text="CFG_UNKNOWN_REFERENCE").first).to_contain_text("alice")


# --- Qui peut entrer --------------------------------------------------------------------------------


def test_designer_is_for_admins_and_a_key_file_moves_between_browsers(world, browser):
    w = world
    # chloe ouvre le concepteur depuis un autre navigateur, avec le fichier exporté à sa première connexion.
    exported = w.exports / "chloe.keyfile.json"
    key = keyfile.open_keyfile(exported.read_bytes(), w.people["chloe"].password)
    assert envelope.kid_of(envelope.public_entry(key)["pub"]) == w.key_ids["chloe"]
    chloe = Person(w, browser, "chloe", w.designer.url, w.people["chloe"].password)
    chloe.import_key(exported)
    page = chloe.page
    page.locator("input[name=password]").fill(chloe.password)
    page.get_by_role("button", name="Se connecter").click()
    expect(page.get_by_role("alert")).to_contain_text("réservé aux administrateurs")
    expect(chloe.goto("/accueil")).to_have_url(re.compile(r"/connexion$"))

    # albert, lui, retrouve sa clé dans un navigateur neuf grâce à son fichier, et entre.
    albert = Person(w, browser, "albert", w.designer.url, w.admins["albert"].password)
    albert.import_key(w.exports / "albert.keyfile.json")
    albert.login()
    expect(albert.goto("/ma-cle").get_by_test_id("key-id")).to_have_text(w.key_ids["albert"])
