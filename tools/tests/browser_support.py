"""Ce dont les tests dans le navigateur ont besoin : la pile, les applications, et des personnes.

Chaque personne a son propre contexte de navigateur, isolé des autres (stockage, sessions) : c'est
l'équivalent d'un profil ou d'une fenêtre privée par personne.
"""

import re
from pathlib import Path
from types import SimpleNamespace

from playwright.sync_api import Browser, Page, expect

from proof import stack
from proof.scenario import RECIPIENT
from proof.webapps import WebApp

ETH = 10**18


def start_world(tmp_path: Path, *, anchor: str | None) -> SimpleNamespace:
    """Lance nœud, HSM, serveur de workflows et les deux applications ; la passerelle si l'ancre est connue.

    Les ports de la passerelle et du serveur sont réservés d'abord : les applications doivent
    connaître leurs adresses, et les serveurs les origines des applications.
    """
    gateway_port, api_port = stack.free_port(), stack.free_port()
    api_url, gateway_url = f"http://127.0.0.1:{api_port}", f"http://127.0.0.1:{gateway_port}"
    wallet = WebApp("wallet", api_url=api_url, gateway_url=gateway_url)
    designer = WebApp("designer", api_url=api_url, gateway_url=gateway_url)
    origins = [wallet.url, designer.url]
    anvil, hsm = stack.Anvil(tmp_path), stack.Hsm(tmp_path)
    w = SimpleNamespace(tmp_path=tmp_path, anvil=anvil, hsm=hsm, wallet=wallet, designer=designer, origins=origins,
                        gateway_port=gateway_port, gateway=None, api_url=api_url, gateway_url=gateway_url, contexts=[])
    if anchor is not None:
        start_gateway(w, anchor)
    w.server = stack.WorkflowServer(tmp_path, gateway_url=gateway_url, port=api_port, allowed_origins=origins, public_url=api_url)
    return w


def start_gateway(w: SimpleNamespace, anchor: str) -> None:
    w.gateway = stack.Gateway(w.tmp_path, anchor=anchor, hsm_url=w.hsm.url, rpc_url=w.anvil.url, port=w.gateway_port,
                              allowed_origins=w.origins)


def stop_world(w: SimpleNamespace) -> None:
    for context in w.contexts:
        context.close()
    w.server.stop()
    if w.gateway:
        w.gateway.stop()
    w.hsm.stop()
    w.anvil.stop()
    w.wallet.stop()
    w.designer.stop()


class Person:
    """Une personne devant son navigateur."""

    def __init__(self, w: SimpleNamespace, browser: Browser, name: str, app_url: str, password: str):
        self.name, self.app_url, self.password = name, app_url, password
        self.context = browser.new_context(accept_downloads=True, locale="fr-FR")
        w.contexts.append(self.context)
        self.page: Page = self.context.new_page()
        self.page.set_default_timeout(15_000)

    def goto(self, path: str) -> Page:
        self.page.goto(self.app_url + path)
        return self.page

    # --- Clé et connexion ---------------------------------------------------------------------

    def import_key(self, key_file: Path) -> None:
        """Première connexion avec un fichier de clé existant (jeu de démonstration)."""
        page = self.goto("/premiere-connexion")
        page.locator("input[name=importPersonId]").fill(self.name)
        page.locator("input[name=keyFile]").set_input_files(str(key_file))
        page.locator("input[name=importPassword]").fill(self.password)
        page.get_by_role("button", name="Importer ce fichier").click()
        expect(page).to_have_url(re.compile(r"/connexion$"))

    def create_key(self, invitation: str, download_to: Path) -> str:
        """Première connexion : crée la clé, télécharge le fichier d'export, dépose la demande. Rend l'identifiant de la clé."""
        page = self.goto("/premiere-connexion")
        page.locator("input[name=personId]").fill(self.name)
        page.locator("input[name=invitation]").fill(invitation)
        page.locator("input[name=password]").fill(self.password)
        page.locator("input[name=confirmation]").fill(self.password)
        page.get_by_role("button", name="Créer ma clé").click()
        key_id = page.get_by_test_id("key-id").inner_text()
        # L'export est obligatoire : le bouton de suite reste inactif tant que le fichier n'est pas téléchargé.
        expect(page.get_by_role("button", name="J'ai conservé mon fichier")).to_be_disabled()
        with page.expect_download() as download:
            page.get_by_role("link", name="Télécharger mon fichier de clé").click()
        download.value.save_as(str(download_to))
        page.get_by_role("button", name="J'ai conservé mon fichier").click()
        expect(page.get_by_text("Votre demande d'enrôlement est déposée")).to_be_visible()
        return key_id

    def login(self) -> None:
        page = self.goto("/connexion")
        page.locator("input[name=password]").fill(self.password)
        page.get_by_role("button", name="Se connecter").click()
        expect(page.get_by_test_id("who")).to_have_text(self.name)

    # --- Signature ----------------------------------------------------------------------------

    def sign(self, button: str, *, password: str | None = None) -> None:
        """Dans le panneau « Ce que vous allez signer » : saisit le mot de passe et signe."""
        panel = self.page.locator("fw-sign-panel")
        expect(panel).to_be_visible()
        panel.locator("input[name=password]").fill(password or self.password)
        panel.get_by_role("button", name=button).click()

    def signed_text(self) -> str:
        """Le texte exact du contenu que l'écran propose de signer."""
        panel = self.page.locator("fw-sign-panel")
        panel.locator("summary").click()
        return panel.locator("pre.signed-text").inner_text()


# --- Gestes du wallet, communs aux scénarios -----------------------------------------------------
# ``w.people`` associe à chaque nom la personne connectée au wallet.


def create_transaction(w: SimpleNamespace, amount: str = "0,25", to: str = RECIPIENT) -> str:
    """bruno compose et signe un transfert ; rend l'empreinte de l'intention."""
    bruno = w.people["bruno"]
    page = bruno.goto("/nouvelle")
    page.locator("input[name=to]").fill(to)
    page.locator("input[name=amount]").fill(amount)
    page.get_by_role("button", name="Relire avant de signer").click()
    bruno.sign("Signer et créer la transaction")
    expect(page).to_have_url(re.compile(r"/transactions/[0-9a-f]{64}$"))
    return page.url.rsplit("/", 1)[1]


def open_task(person: Person, intent_hash: str):
    """La personne ouvre, depuis « Mes tâches », la tâche qui porte sur cette transaction."""
    page = person.goto("/taches")
    page.locator(f"a[href$='/transactions/{intent_hash}']").click()
    expect(page).to_have_url(re.compile(intent_hash))
    return page


def state_of(person: Person):
    return person.page.get_by_test_id("state")


def validate(w, who: str, intent_hash: str, step: int) -> None:
    person = w.people[who]
    page = open_task(person, intent_hash)
    page.get_by_role("button", name=f"Valider l'étape {step}").click()
    person.sign("Signer la validation")
    expect(page.get_by_test_id("no-action")).to_be_visible()
