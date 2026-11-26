"""Constructeurs des contenus signés (docs/PROTOCOL.md, section « Objets »).

Chaque fonction rend le contenu sous forme de dictionnaire ; :func:`encode` en fait les octets
qui seront signés. Aucune forme canonique n'est imposée : ce sont les octets produits ici qui
font foi, et les vérificateurs les relisent tels quels.
"""

import json
import os

from . import b64

VERSION = 1


def new_id() -> str:
    """Identifiant aléatoire d'un objet : 16 octets, en base64url."""
    return b64.encode(os.urandom(16))


def encode(content: dict, *, pretty: bool = False, ascii_only: bool = False) -> bytes:
    """Octets d'un contenu. Les variantes de mise en forme servent aux vecteurs de test."""
    if pretty:
        text = json.dumps(content, ensure_ascii=ascii_only, indent=2)
    else:
        text = json.dumps(content, ensure_ascii=ascii_only, separators=(",", ":"))
    return text.encode("utf-8")


def _base(typ: str, signer: str, iat: int, ident: str | None) -> dict:
    return {"typ": typ, "v": VERSION, "id": ident or new_id(), "signer": signer, "iat": iat}


def login(signer: str, iat: int, *, aud: str, challenge: str, exp: int, ident: str | None = None) -> dict:
    """Connexion par défi signé."""
    return _base("custody.login", signer, iat, ident) | {"aud": aud, "challenge": challenge, "exp": exp}


def enrolment(signer: str, iat: int, *, invitation: str, keys: list, ident: str | None = None) -> dict:
    """Demande d'enrôlement : la nouvelle clé prouve qu'elle est détenue."""
    return _base("custody.enrolment", signer, iat, ident) | {"invitation": invitation, "keys": keys}


def config(
    signer: str,
    iat: int,
    *,
    seq: int,
    prev: str | None,
    admin_quorum: int,
    admins: list,
    users: list,
    groups: list,
    networks: list,
    accounts: list,
    workflows: list,
    max_intent_lifetime: int,
    ident: str | None = None,
) -> dict:
    """Une version de la configuration."""
    return _base("custody.config", signer, iat, ident) | {
        "seq": seq,
        "prev": prev,
        "adminQuorum": admin_quorum,
        "admins": admins,
        "users": users,
        "groups": groups,
        "networks": networks,
        "accounts": accounts,
        "workflows": workflows,
        "maxIntentLifetime": max_intent_lifetime,
    }


def config_approval(signer: str, iat: int, *, config_hash: str, seq: int, ident: str | None = None) -> dict:
    """Approbation d'une version de configuration par un administrateur de la version précédente."""
    return _base("custody.config-approval", signer, iat, ident) | {"config": config_hash, "seq": seq}


def intent_eth_transfer(
    signer: str,
    iat: int,
    *,
    config_hash: str,
    account: str,
    network: str,
    to: str,
    amount_wei: str,
    exp: int,
    ident: str | None = None,
) -> dict:
    """Intention de transfert d'ETH."""
    return _base("custody.intent", signer, iat, ident) | {
        "config": config_hash,
        "account": account,
        "kind": "eth.transfer",
        "params": {"network": network, "to": to, "amountWei": amount_wei},
        "exp": exp,
    }


def validation(
    signer: str,
    iat: int,
    *,
    intent_hash: str,
    step: int,
    decision: str,
    prev: list,
    comment: str | None = None,
    ident: str | None = None,
) -> dict:
    """Validation ou rejet d'une étape. ``prev`` : empreintes des validations de l'étape précédente."""
    content = _base("custody.validation", signer, iat, ident) | {
        "intent": intent_hash,
        "step": step,
        "decision": decision,
        "prev": sorted(prev),
    }
    if comment is not None:
        content["comment"] = comment
    return content


def send_order(
    signer: str, iat: int, *, intent_hash: str, validations: list, exp: int, ident: str | None = None
) -> dict:
    """Ordre d'envoi : cite les validations de la dernière étape."""
    return _base("custody.send-order", signer, iat, ident) | {
        "intent": intent_hash,
        "validations": sorted(validations),
        "exp": exp,
    }


def cancellation(
    signer: str, iat: int, *, intent_hash: str, comment: str | None = None, ident: str | None = None
) -> dict:
    """Annulation d'une transaction par son créateur."""
    content = _base("custody.cancellation", signer, iat, ident) | {"intent": intent_hash}
    if comment is not None:
        content["comment"] = comment
    return content
