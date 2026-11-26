"""Le petit monde des vecteurs de règles : personnages, configuration de test, chaînes.

La configuration de test est plus riche que celle de la démonstration : des personnes y
appartiennent à plusieurs groupes, pour que chaque règle puisse être mise en défaut seule.

    grp-a (initiateurs) : bruno, basile, fanny
    grp-b (étape 1, quorum 1) : chloe, clara, basile
    grp-c (étape 2, quorum 2) : david, emma, eric, clara
    grp-send (envoi) : fanny, felix, eric

Ainsi basile peut créer et tenter de valider, clara tenter de valider deux étapes, eric tenter de
valider puis d'envoyer, fanny tenter de créer puis d'envoyer.
"""

import copy

from custody import b64, envelope, objects

from .base import DEMO_RECIPIENT, NAMES, T0, account_keys, content_hash, fixed_id, private_key, pub

ADMINS = ("alice", "albert", "anna")
USERS = ("bruno", "basile", "chloe", "clara", "david", "emma", "eric", "fanny", "felix")
# Les adresses des comptes sont celles des clés de test du HSM (keys.json, « accounts ») : la
# passerelle contrôle que l'adresse d'un compte est bien celle de sa clé.
_ACCOUNTS = account_keys()
ACCOUNT_ADDRESS = _ACCOUNTS["hsm-key-1"]["address"]
FROZEN_ADDRESS = _ACCOUNTS["hsm-key-2"]["address"]
IDLE_ADDRESS = _ACCOUNTS["hsm-key-3"]["address"]


class World:
    """Signe au nom des personnages avec les clés de test."""

    def __init__(self, keys: dict):
        self.keys = keys

    def pub(self, persona: str) -> dict:
        return pub(self.keys, persona)

    def person(self, persona: str, **override) -> dict:
        return {"id": persona, "name": NAMES[persona], "keys": [self.pub(persona)]} | override

    def sign(self, content: dict, *signers: str) -> bytes:
        """Enveloppe signée par ``signers`` ; par défaut, par la personne que nomme ``signer``."""
        return self.sign_bytes(objects.encode(content), *(signers or (content["signer"],)))

    def sign_bytes(self, payload: bytes, *signers: str) -> bytes:
        return envelope.sign(payload, [private_key(self.keys, signer) for signer in signers])


def encoded(envelope_bytes: bytes) -> str:
    """Une enveloppe telle qu'elle figure dans un fichier de vecteurs."""
    return b64.encode(envelope_bytes)


def initial_config(world: World, case: str, **override) -> dict:
    """Version initiale : trois administrateurs, quorum de deux, ni compte ni workflow."""
    content = objects.config(
        "alice", T0, seq=0, prev=None, admin_quorum=2,
        admins=[world.person(admin) for admin in ADMINS],
        users=[], groups=[], networks=[], accounts=[], workflows=[],
        max_intent_lifetime=86_400, ident=fixed_id(f"{case}:v0"),
    )
    return content | override


def rich_config(world: World, case: str, prev: str, seq: int = 1, signer: str = "alice") -> dict:
    """Version de test complète (voir l'en-tête du module)."""
    def account(ident, name, address, key_ref, active=True):
        return {"id": ident, "name": name, "network": "local", "address": address, "keyRef": key_ref, "active": active}

    def workflow(ident, account_id):
        return {
            "id": ident, "name": f"Transfert depuis {account_id}", "account": account_id,
            "intentKind": "eth.transfer", "initiatorGroup": "grp-a",
            "steps": [{"group": "grp-b", "quorum": 1}, {"group": "grp-c", "quorum": 2}],
            "senderGroup": "grp-send",
        }

    return objects.config(
        signer, T0 + 600 * seq, seq=seq, prev=prev, admin_quorum=2,
        admins=[world.person(admin) for admin in ADMINS],
        users=[world.person(user) for user in USERS],
        groups=[
            {"id": "grp-a", "name": "Initiateurs", "members": ["bruno", "basile", "fanny"]},
            {"id": "grp-b", "name": "Contrôle", "members": ["chloe", "clara", "basile"]},
            {"id": "grp-c", "name": "Direction", "members": ["david", "emma", "eric", "clara"]},
            {"id": "grp-send", "name": "Envoi", "members": ["fanny", "felix", "eric"]},
        ],
        networks=[
            {"id": "local", "name": "Nœud Ethereum local", "chainId": 31337, "maxFeePerGasWei": "100000000000", "maxPriorityFeePerGasWei": "2000000000"},
            {"id": "sepolia", "name": "Sepolia", "chainId": 11155111, "maxFeePerGasWei": "100000000000", "maxPriorityFeePerGasWei": "2000000000"},
        ],
        accounts=[
            account("acc-main", "Compte principal", ACCOUNT_ADDRESS, "hsm-key-1"),
            account("acc-frozen", "Compte gelé", FROZEN_ADDRESS, "hsm-key-2", active=False),
            account("acc-idle", "Compte sans workflow", IDLE_ADDRESS, "hsm-key-3"),
        ],
        workflows=[workflow("wf-main", "acc-main"), workflow("wf-frozen", "acc-frozen")],
        max_intent_lifetime=86_400, ident=fixed_id(f"{case}:v{seq}"),
    )


def approval(world: World, case: str, admin: str, config_hash: str, seq: int, signed_by: str | None = None) -> bytes:
    content = objects.config_approval(
        admin, T0 + 600 * seq + 60, config_hash=config_hash, seq=seq, ident=fixed_id(f"{case}:approval:{seq}:{admin}")
    )
    return world.sign(content, signed_by or admin)


class Chain:
    """Chaîne de configuration en construction, telle qu'elle figurera dans un fichier de vecteurs."""

    def __init__(self, world: World, case: str, initial: dict | None = None, initial_envelope: bytes | None = None):
        self.world, self.case = world, case
        first = initial_envelope or world.sign(initial or initial_config(world, case))
        self.anchor = content_hash(first)
        self.steps = [{"config": encoded(first), "approvals": []}]
        self.hashes = [self.anchor]

    @property
    def head(self) -> str:
        return self.hashes[-1]

    @property
    def seq(self) -> int:
        return len(self.steps)

    def add(self, content: dict, approvers=("alice", "albert"), *, signed_by: str | None = None, approvals: list | None = None, envelope_bytes: bytes | None = None) -> "Chain":
        """Ajoute une version ; ``approvals`` remplace les approbations calculées."""
        data = envelope_bytes or self.world.sign(content, signed_by or content["signer"])
        digest = content_hash(data)
        if approvals is None:
            approvals = [approval(self.world, self.case, admin, digest, content["seq"]) for admin in approvers]
        self.steps.append({"config": encoded(data), "approvals": [encoded(item) for item in approvals]})
        self.hashes.append(digest)
        return self

    def add_rich(self, mutate=None, approvers=("alice", "albert"), signer: str = "alice") -> "Chain":
        """Ajoute la version de test, éventuellement modifiée par ``mutate(contenu)``."""
        content = rich_config(self.world, self.case, self.head, self.seq, signer)
        if mutate:
            mutate(content)
        return self.add(content, approvers)

    def document(self) -> dict:
        return {"anchor": self.anchor, "steps": copy.deepcopy(self.steps)}


def by_id(items: list, ident: str) -> dict:
    """L'élément d'une liste de la configuration qui porte cet identifiant."""
    return next(item for item in items if item["id"] == ident)


RECIPIENT = DEMO_RECIPIENT
