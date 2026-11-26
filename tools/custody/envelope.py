"""Enveloppe signée : JWS, sérialisation JSON générale, ES256 (docs/PROTOCOL.md).

Implémentation Python indépendante de celles de Java et de TypeScript. Elle sert à l'outillage
(jeu de démonstration, vecteurs de test) et aux tests de bout en bout ; elle sait aussi signer,
ce que les serveurs Java ne font jamais.
"""

import hashlib
import json
import re
from dataclasses import dataclass

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat
from cryptography.hazmat.primitives.asymmetric.utils import (
    decode_dss_signature,
    encode_dss_signature,
)

from . import b64, errors, strictjson
from .errors import ProtocolError

MAX_ENVELOPE_BYTES = 1_048_576
MAX_SIGNATURES = 4
SUPPORTED_ALGS = ("ES256",)

_TYP = re.compile(r"custody\.[a-z][a-z0-9-]{0,39}\Z")
_ID = re.compile(r"[A-Za-z0-9_-]{22}\Z")
_SIGNER = re.compile(r"[a-z0-9][a-z0-9._-]{0,63}\Z")
_KID = re.compile(r"[0-9a-f]{64}\Z")


def is_int(value) -> bool:
    """Vrai pour un entier JSON (``bool`` hérite de ``int`` en Python : il est exclu)."""
    return isinstance(value, int) and not isinstance(value, bool)


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def kid_of(pub_b64: str) -> str:
    """Identifiant d'une clé : SHA-256 des octets de la clé publique, en hexadécimal."""
    return sha256_hex(b64.decode(pub_b64))


@dataclass(frozen=True)
class SignatureEntry:
    alg: str
    kid: str
    protected_b64: str
    signature: bytes


@dataclass(frozen=True)
class Envelope:
    """Enveloppe lue et contrôlée dans sa forme ; les signatures restent à vérifier."""

    payload_b64: str
    payload_bytes: bytes
    payload: dict
    signatures: tuple

    @property
    def typ(self) -> str:
        return self.payload["typ"]

    @property
    def signer(self) -> str:
        return self.payload["signer"]

    @property
    def content_hash(self) -> str:
        """Empreinte par laquelle les autres objets citent celui-ci : celle du contenu."""
        return sha256_hex(self.payload_bytes)


def _b64(text) -> bytes:
    try:
        return b64.decode(text)
    except ValueError as exc:
        raise ProtocolError(errors.ENV_BASE64, str(exc)) from exc


def parse(data: bytes) -> Envelope:
    """Lit une enveloppe et contrôle sa forme, dans l'ordre fixé par PROTOCOL.md."""
    if len(data) > MAX_ENVELOPE_BYTES:
        raise ProtocolError(errors.ENV_TOO_LARGE)

    # 1. Forme de l'enveloppe
    try:
        env = strictjson.loads(data)
    except strictjson.StrictJsonError as exc:
        raise ProtocolError(errors.ENV_MALFORMED, str(exc)) from exc
    if not isinstance(env, dict) or set(env) != {"payload", "signatures"}:
        raise ProtocolError(errors.ENV_MALFORMED, "membres de l'enveloppe")
    entries = env["signatures"]
    if (
        not isinstance(env["payload"], str)
        or not isinstance(entries, list)
        or not 1 <= len(entries) <= MAX_SIGNATURES
    ):
        raise ProtocolError(errors.ENV_MALFORMED, "types de l'enveloppe")
    for entry in entries:
        if (
            not isinstance(entry, dict)
            or set(entry) != {"protected", "signature"}
            or not isinstance(entry["protected"], str)
            or not isinstance(entry["signature"], str)
        ):
            raise ProtocolError(errors.ENV_MALFORMED, "entrée de signature")

    # 2. Base64url
    payload_bytes = _b64(env["payload"])
    decoded = [(_b64(e["protected"]), _b64(e["signature"])) for e in entries]

    # 3. Contenu
    try:
        payload = strictjson.loads(payload_bytes)
    except strictjson.StrictJsonError as exc:
        raise ProtocolError(errors.ENV_PAYLOAD_JSON, str(exc)) from exc
    if not isinstance(payload, dict):
        raise ProtocolError(errors.ENV_PAYLOAD_JSON, "le contenu n'est pas un objet")
    typ, version, ident = payload.get("typ"), payload.get("v"), payload.get("id")
    signer, iat = payload.get("signer"), payload.get("iat")
    if (
        not isinstance(typ, str)
        or not _TYP.match(typ)
        or not is_int(version)
        or version != 1
        or not isinstance(ident, str)
        or not _ID.match(ident)
        or not isinstance(signer, str)
        or not _SIGNER.match(signer)
        or not is_int(iat)
        or iat < 0
    ):
        raise ProtocolError(errors.ENV_PAYLOAD_FIELDS)
    try:
        b64.decode(ident)
    except ValueError as exc:
        raise ProtocolError(errors.ENV_PAYLOAD_FIELDS, "id non canonique") from exc

    # 4. En-têtes protégés
    signatures = []
    for entry, (protected_bytes, signature) in zip(entries, decoded):
        try:
            header = strictjson.loads(protected_bytes)
        except strictjson.StrictJsonError as exc:
            raise ProtocolError(errors.ENV_HEADER, str(exc)) from exc
        if (
            not isinstance(header, dict)
            or set(header) != {"alg", "kid", "typ"}
            or not all(isinstance(header[k], str) for k in header)
            or not _KID.match(header["kid"])
        ):
            raise ProtocolError(errors.ENV_HEADER)
        if header["alg"] not in SUPPORTED_ALGS:
            raise ProtocolError(errors.ENV_ALG, header["alg"])
        if header["typ"] != typ:
            raise ProtocolError(errors.ENV_TYPE_MISMATCH)
        signatures.append(
            SignatureEntry(header["alg"], header["kid"], entry["protected"], signature)
        )

    # 5. Une clé ne signe qu'une fois
    if len({s.kid for s in signatures}) != len(signatures):
        raise ProtocolError(errors.ENV_SIG_DUPLICATE)

    return Envelope(env["payload"], payload_bytes, payload, tuple(signatures))


def _load_public(pub_b64: str) -> ec.EllipticCurvePublicKey:
    try:
        raw = b64.decode(pub_b64)
        if len(raw) != 65 or raw[0] != 4:
            raise ValueError("point non compressé de 65 octets attendu")
        return ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256R1(), raw)
    except ValueError as exc:
        raise ProtocolError(errors.ENV_KEY_INVALID, str(exc)) from exc


def verify(envelope: Envelope, keys: list, expected_typ: str | None = None) -> None:
    """Vérifie les signatures d'une enveloppe déjà lue.

    ``keys`` est la liste des clés inscrites pour le signataire (``[{"alg", "pub"}]``) :
    chacune doit avoir signé, et aucune autre clé ne doit avoir signé.
    """
    if expected_typ is not None and envelope.typ != expected_typ:
        raise ProtocolError(errors.ENV_TYPE_UNEXPECTED)

    registered = {}
    for key in keys:
        public = _load_public(key["pub"])
        registered[kid_of(key["pub"])] = (key["alg"], public)

    for sig in envelope.signatures:
        if sig.kid not in registered:
            raise ProtocolError(errors.ENV_KEY_UNKNOWN, sig.kid)
        if registered[sig.kid][0] != sig.alg:
            raise ProtocolError(errors.ENV_ALG_MISMATCH)
    signed = {sig.kid for sig in envelope.signatures}
    if any(kid not in signed for kid in registered):
        raise ProtocolError(errors.ENV_KEY_MISSING)

    for sig in envelope.signatures:
        signing_input = f"{sig.protected_b64}.{envelope.payload_b64}".encode("ascii")
        if len(sig.signature) != 64:
            raise ProtocolError(errors.ENV_SIG_INVALID, "longueur")
        der = encode_dss_signature(
            int.from_bytes(sig.signature[:32], "big"), int.from_bytes(sig.signature[32:], "big")
        )
        try:
            registered[sig.kid][1].verify(der, signing_input, ec.ECDSA(hashes.SHA256()))
        except InvalidSignature as exc:
            raise ProtocolError(errors.ENV_SIG_INVALID) from exc


def open_envelope(data: bytes, keys: list, expected_typ: str | None = None) -> Envelope:
    """Lit puis vérifie : la forme la plus courante."""
    envelope = parse(data)
    verify(envelope, keys, expected_typ)
    return envelope


# --- Signature (outillage seulement) -------------------------------------------------------


def public_entry(private_key: ec.EllipticCurvePrivateKey) -> dict:
    """Entrée de clé publique telle qu'elle figure dans la configuration."""
    raw = private_key.public_key().public_bytes(Encoding.X962, PublicFormat.UncompressedPoint)
    return {"alg": "ES256", "pub": b64.encode(raw)}


def sign_entry(private_key: ec.EllipticCurvePrivateKey, payload_b64: str, typ: str) -> dict:
    """Une entrée de signature complète pour un contenu déjà encodé."""
    kid = kid_of(public_entry(private_key)["pub"])
    header = json.dumps({"alg": "ES256", "kid": kid, "typ": typ}, separators=(",", ":"))
    protected_b64 = b64.encode(header.encode("utf-8"))
    # Signature déterministe (RFC 6979) : pas d'aléa à fournir, et des vecteurs de test stables.
    der = private_key.sign(
        f"{protected_b64}.{payload_b64}".encode("ascii"),
        ec.ECDSA(hashes.SHA256(), deterministic_signing=True),
    )
    r, s = decode_dss_signature(der)
    return {
        "protected": protected_b64,
        "signature": b64.encode(r.to_bytes(32, "big") + s.to_bytes(32, "big")),
    }


def sign(payload_bytes: bytes, private_keys: list) -> bytes:
    """Signe les octets exacts d'un contenu avec toutes les clés du signataire."""
    typ = strictjson.loads(payload_bytes)["typ"]
    payload_b64 = b64.encode(payload_bytes)
    envelope = {
        "payload": payload_b64,
        "signatures": [sign_entry(key, payload_b64, typ) for key in private_keys],
    }
    return json.dumps(envelope, separators=(",", ":")).encode("utf-8")
