"""Jeu de démonstration : met une pile en service dans l'état du scénario du plan.

Administrateurs alice et albert ; bruno (groupe A), chloe (B), david et emma (C), fanny (envoi) ;
un compte dont la clé est créée dans le HSM ; le workflow A×1 → B×1 → C×2 → envoi.

Tout passe par l'API du serveur de workflows, comme le feraient les écrans : enrôlements,
initialisation, brouillon figé puis approuvé par les deux administrateurs. Les personnages signent
avec les clés de test de ``protocol/vectors/keys.json`` ; leurs fichiers de clé, à importer dans
le wallet ou le concepteur, sont écrits dans un dossier.

Ces clés sont publiques : ce jeu ne sert qu'à la démonstration et aux tests.
"""

from pathlib import Path
from types import SimpleNamespace

import requests

from custody import keyfile
from vectorgen.base import private_key

from .scenario import ADMINS, USERS, Scenario, content_hash, encoded

KEY_PASSWORD = "Démonstration 2026"


class Api:
    """Le serveur de workflows, vu par les personnages : chacun a sa session."""

    def __init__(self, url: str, scenario: Scenario):
        self.url, self.scenario = url, scenario
        self.tokens = {}

    def raw(self, method: str, path: str, body: dict | None = None, authorization: str | None = None):
        headers = {"Authorization": authorization} if authorization else {}
        return requests.request(method, self.url + path, json=body, headers=headers, timeout=60)

    def login(self, who: str) -> str:
        challenge = self.raw("POST", "/api/auth/challenge").json()
        answer = self.raw("POST", "/api/auth/login", {"login": encoded(self.scenario.login(who, challenge["aud"], challenge["challenge"]))})
        answer.raise_for_status()
        self.tokens[who] = answer.json()["token"]
        return self.tokens[who]

    def call(self, who: str, method: str, path: str, body: dict | None = None):
        if who not in self.tokens:
            self.login(who)
        return self.raw(method, path, body, authorization=f"Bearer {self.tokens[who]}")


def write_key_files(scenario: Scenario, directory: Path, password: str = KEY_PASSWORD) -> dict:
    """Écrit le fichier de clé de chaque personnage ; rend leurs chemins."""
    directory.mkdir(parents=True, exist_ok=True)
    paths = {}
    for persona in ADMINS + USERS:
        path = directory / f"{persona}.keyfile.json"
        path.write_bytes(keyfile.create(private_key(scenario.world.keys, persona), password))
        paths[persona] = path
    return paths


def seed(api_url: str, bootstrap_code: str, scenario: Scenario, initial: bytes) -> SimpleNamespace:
    """Initialise le serveur et publie la configuration de démonstration.

    La passerelle doit déjà avoir pour ancre l'empreinte de ``initial``.
    """
    api = Api(api_url, scenario)
    bootstrap = f"Bootstrap {bootstrap_code}"
    for admin in ADMINS:
        api.raw("POST", "/api/enrolments", {"enrolment": encoded(scenario.enrolment(admin, bootstrap_code))}).raise_for_status()
    state = api.raw("POST", "/api/bootstrap", {"config": encoded(initial)}, authorization=bootstrap).json()
    if state.get("state") != "INITIALIZED":
        raise RuntimeError(f"initialisation refusée : {state}")
    anchor = content_hash(initial)

    for user in USERS:
        code = api.call("alice", "POST", "/api/invitations", {"personId": user}).json()["code"]
        api.raw("POST", "/api/enrolments", {"enrolment": encoded(scenario.enrolment(user, code))}).raise_for_status()

    key = api.call("alice", "POST", "/api/config/keys").json()
    version = scenario.world.sign(scenario.demo_content(anchor, key["keyRef"], key["address"]))
    config_hash = content_hash(version)
    draft = api.call("alice", "POST", "/api/config/drafts", {"content": {"note": "jeu de démonstration"}}).json()["id"]
    api.call("alice", "POST", f"/api/config/drafts/{draft}/freeze", {"config": encoded(version)}).raise_for_status()
    published = None
    for admin in ADMINS:
        published = api.call(admin, "POST", f"/api/config/drafts/{draft}/approvals", {"approval": encoded(scenario.approval(admin, config_hash, 1))}).json()
    if published["status"] != "PUBLISHED":
        raise RuntimeError(f"publication refusée : {published}")
    return SimpleNamespace(api=api, anchor=anchor, config_hash=config_hash, key_ref=key["keyRef"], account=key["address"])
