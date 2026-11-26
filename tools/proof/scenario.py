"""Le scénario de démonstration du plan, construit et signé en Python.

Administrateurs : alice et albert. Utilisateurs : bruno (groupe A), chloe (B), david et emma (C),
fanny (envoi). Workflow : A×1 → B×1 → C×2 → envoi.

Les objets sont signés avec les clés de test de ``protocol/vectors/keys.json`` et datés de
l'instant courant : ils sont faits pour être présentés à de vrais services.
"""

import json
import time
from pathlib import Path

from custody import b64, objects
from vectorgen.base import NAMES, content_hash
from vectorgen.world import World

ROOT = Path(__file__).resolve().parent.parent.parent
RECIPIENT = "0x70997970c51812dc3a010c7d01b50e0d17dc79c8"
QUARTER_ETH = 250_000_000_000_000_000
ADMINS = ("alice", "albert")
USERS = ("bruno", "chloe", "david", "emma", "fanny")


def encoded(envelope_bytes: bytes) -> str:
    return b64.encode(envelope_bytes)


class Scenario:
    """Fabrique les objets signés du scénario."""

    def __init__(self):
        keys = json.loads((ROOT / "protocol" / "vectors" / "keys.json").read_text(encoding="utf-8"))
        self.world = World(keys)

    # --- Configuration ------------------------------------------------------------------------

    def initial_content(self) -> dict:
        """Version initiale : deux administrateurs, quorum de deux."""
        return objects.config(
            "alice", int(time.time()), seq=0, prev=None, admin_quorum=2,
            admins=[self.world.person(admin) for admin in ADMINS],
            users=[], groups=[], networks=[], accounts=[], workflows=[], max_intent_lifetime=86_400,
        )

    def initial(self) -> bytes:
        return self.world.sign(self.initial_content())

    def demo_content(self, prev: str, key_ref: str, address: str, seq: int = 1, **changes) -> dict:
        """Version de démonstration : utilisateurs, groupes, réseau local, un compte, son workflow."""
        content = objects.config(
            "alice", int(time.time()), seq=seq, prev=prev, admin_quorum=2,
            admins=[self.world.person(admin) for admin in ADMINS],
            users=[self.world.person(user) for user in USERS],
            groups=[
                {"id": "grp-a", "name": "Groupe A — initiateurs", "members": ["bruno"]},
                {"id": "grp-b", "name": "Groupe B", "members": ["chloe"]},
                {"id": "grp-c", "name": "Groupe C", "members": ["david", "emma"]},
                {"id": "grp-send", "name": "Envoi", "members": ["fanny"]},
            ],
            networks=[{"id": "local", "name": "Nœud Ethereum local", "chainId": 31337, "maxFeePerGasWei": "100000000000", "maxPriorityFeePerGasWei": "2000000000"}],
            accounts=[{"id": "acc-main", "name": "Compte principal", "network": "local", "address": address, "keyRef": key_ref, "active": True}],
            workflows=[{
                "id": "wf-main", "name": "Transfert standard", "account": "acc-main", "intentKind": "eth.transfer",
                "initiatorGroup": "grp-a", "steps": [{"group": "grp-b", "quorum": 1}, {"group": "grp-c", "quorum": 2}],
                "senderGroup": "grp-send",
            }],
            max_intent_lifetime=86_400,
        )
        content.update(changes)
        return content

    def approval(self, admin: str, config_hash: str, seq: int) -> bytes:
        return self.world.sign(objects.config_approval(admin, int(time.time()), config_hash=config_hash, seq=seq))

    # --- Transaction --------------------------------------------------------------------------

    def intent(self, config_hash: str, *, creator: str = "bruno", amount_wei: int = QUARTER_ETH, lifetime: int = 3600, to: str = RECIPIENT) -> bytes:
        now = int(time.time())
        return self.world.sign(objects.intent_eth_transfer(
            creator, now, config_hash=config_hash, account="acc-main", network="local", to=to,
            amount_wei=str(amount_wei), exp=now + lifetime,
        ))

    def validation(self, who: str, intent: bytes, step: int, previous: list, decision: str = "approve") -> bytes:
        return self.world.sign(objects.validation(
            who, int(time.time()), intent_hash=content_hash(intent), step=step, decision=decision,
            prev=[content_hash(item) for item in previous],
        ))

    def send_order(self, who: str, intent: bytes, last_step: list, lifetime: int = 600) -> bytes:
        now = int(time.time())
        return self.world.sign(objects.send_order(
            who, now, intent_hash=content_hash(intent), validations=[content_hash(item) for item in last_step], exp=now + lifetime,
        ))

    def cancellation(self, who: str, intent: bytes) -> bytes:
        return self.world.sign(objects.cancellation(who, int(time.time()), intent_hash=content_hash(intent)))

    def login(self, who: str, aud: str, challenge: str) -> bytes:
        now = int(time.time())
        return self.world.sign(objects.login(who, now, aud=aud, challenge=challenge, exp=now + 60))

    def enrolment(self, who: str, invitation: str) -> bytes:
        return self.world.sign(objects.enrolment(who, int(time.time()), invitation=invitation, keys=[self.world.pub(who)]))

    def dossier(self, config_hash: str, **intent_options) -> dict:
        """Dossier d'autorisation complet du scénario, prêt à être présenté à la passerelle."""
        intent = self.intent(config_hash, **intent_options)
        step1 = [self.validation("chloe", intent, 1, [])]
        step2 = [self.validation(who, intent, 2, step1) for who in ("david", "emma")]
        order = self.send_order("fanny", intent, step2)
        return {
            "intentHash": content_hash(intent),
            "body": {"intent": encoded(intent), "validations": [encoded(item) for item in step1 + step2], "sendOrder": encoded(order)},
        }


__all__ = ["ADMINS", "NAMES", "QUARTER_ETH", "RECIPIENT", "Scenario", "USERS", "content_hash", "encoded"]
