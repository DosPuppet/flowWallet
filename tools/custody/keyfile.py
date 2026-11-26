"""Fichier de clé d'un utilisateur (docs/PROTOCOL.md, section « Fichier de clé »).

Le fichier contient la clé privée ECDSA P-256 au format PKCS#8, chiffrée en AES-256-GCM sous une
clé dérivée du mot de passe par PBKDF2-HMAC-SHA256. Il est produit par le navigateur à
l'enrôlement (export obligatoire) ou par le jeu de démonstration, et relu par l'un ou l'autre.
"""

import json
import os
import unicodedata

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.pbkdf2 import PBKDF2HMAC

from . import b64, errors, strictjson
from .envelope import is_int, public_entry
from .errors import ProtocolError

TYP = "custody.keyfile"
KDF_NAME = "PBKDF2-HMAC-SHA256"
CIPHER_NAME = "AES-256-GCM"
MIN_ITERATIONS = 600_000
MAX_ITERATIONS = 10_000_000
MAX_KEYFILE_BYTES = 8_192


def _derive(password: str, salt: bytes, iterations: int) -> bytes:
    # Le mot de passe est normalisé (NFC) : « é » saisi de deux façons donne la même clé.
    secret = unicodedata.normalize("NFC", password).encode("utf-8")
    return PBKDF2HMAC(hashes.SHA256(), 32, salt, iterations).derive(secret)


def _aad(alg: str, pub_b64: str) -> bytes:
    # Les champs en clair sont liés au chiffré : on ne peut pas les échanger entre deux fichiers.
    return f"{TYP}:1:{alg}:{pub_b64}".encode("utf-8")


def create(
    private_key: ec.EllipticCurvePrivateKey,
    password: str,
    iterations: int = MIN_ITERATIONS,
    *,
    salt: bytes | None = None,
    iv: bytes | None = None,
) -> bytes:
    """Produit le texte du fichier de clé (JSON, UTF-8).

    ``salt`` et ``iv`` sont tirés au hasard ; ne les fournir que pour produire des vecteurs de
    test stables.
    """
    entry = public_entry(private_key)
    salt, iv = salt or os.urandom(16), iv or os.urandom(12)
    pkcs8 = private_key.private_bytes(
        serialization.Encoding.DER,
        serialization.PrivateFormat.PKCS8,
        serialization.NoEncryption(),
    )
    ciphertext = AESGCM(_derive(password, salt, iterations)).encrypt(
        iv, pkcs8, _aad(entry["alg"], entry["pub"])
    )
    document = {
        "typ": TYP,
        "v": 1,
        "alg": entry["alg"],
        "pub": entry["pub"],
        "kdf": {"name": KDF_NAME, "iterations": iterations, "salt": b64.encode(salt)},
        "cipher": {"name": CIPHER_NAME, "iv": b64.encode(iv)},
        "ciphertext": b64.encode(ciphertext),
    }
    return json.dumps(document, indent=2).encode("utf-8")


def open_keyfile(data: bytes, password: str) -> ec.EllipticCurvePrivateKey:
    """Lit un fichier de clé et rend la clé privée ; lève :class:`ProtocolError` sinon."""
    if len(data) > MAX_KEYFILE_BYTES:
        raise ProtocolError(errors.KEYFILE_MALFORMED, "fichier trop grand")
    try:
        doc = strictjson.loads(data)
    except strictjson.StrictJsonError as exc:
        raise ProtocolError(errors.KEYFILE_MALFORMED, str(exc)) from exc

    # 1. Forme
    if not isinstance(doc, dict) or set(doc) != {"typ", "v", "alg", "pub", "kdf", "cipher", "ciphertext"}:
        raise ProtocolError(errors.KEYFILE_MALFORMED, "membres")
    kdf, cipher = doc["kdf"], doc["cipher"]
    if (
        doc["typ"] != TYP
        or not is_int(doc["v"])
        or not isinstance(doc["alg"], str)
        or not isinstance(doc["pub"], str)
        or not isinstance(doc["ciphertext"], str)
        or not isinstance(kdf, dict)
        or set(kdf) != {"name", "iterations", "salt"}
        or not isinstance(kdf["name"], str)
        or not is_int(kdf["iterations"])
        or not isinstance(kdf["salt"], str)
        or not isinstance(cipher, dict)
        or set(cipher) != {"name", "iv"}
        or not isinstance(cipher["name"], str)
        or not isinstance(cipher["iv"], str)
    ):
        raise ProtocolError(errors.KEYFILE_MALFORMED, "types")

    # 2. Algorithmes
    if doc["v"] != 1 or doc["alg"] != "ES256" or kdf["name"] != KDF_NAME or cipher["name"] != CIPHER_NAME:
        raise ProtocolError(errors.KEYFILE_UNSUPPORTED)

    # 3. Valeurs binaires
    try:
        pub, salt, iv = b64.decode(doc["pub"]), b64.decode(kdf["salt"]), b64.decode(cipher["iv"])
        ciphertext = b64.decode(doc["ciphertext"])
    except ValueError as exc:
        raise ProtocolError(errors.KEYFILE_MALFORMED, str(exc)) from exc
    if len(pub) != 65 or len(salt) != 16 or len(iv) != 12 or len(ciphertext) < 16:
        raise ProtocolError(errors.KEYFILE_MALFORMED, "longueurs")

    # 4. Coût de la dérivation
    if not MIN_ITERATIONS <= kdf["iterations"] <= MAX_ITERATIONS:
        raise ProtocolError(errors.KEYFILE_WEAK_KDF)

    # 5. Déchiffrement : mauvais mot de passe et fichier altéré donnent le même refus.
    try:
        pkcs8 = AESGCM(_derive(password, salt, kdf["iterations"])).decrypt(
            iv, ciphertext, _aad(doc["alg"], doc["pub"])
        )
    except InvalidTag as exc:
        raise ProtocolError(errors.KEYFILE_DECRYPT) from exc

    # 6. La clé déchiffrée est bien celle qu'annonce le fichier.
    try:
        private_key = serialization.load_der_private_key(pkcs8, password=None)
    except (ValueError, TypeError) as exc:
        raise ProtocolError(errors.KEYFILE_KEY_MISMATCH, str(exc)) from exc
    if (
        not isinstance(private_key, ec.EllipticCurvePrivateKey)
        or not isinstance(private_key.curve, ec.SECP256R1)
        or public_entry(private_key)["pub"] != doc["pub"]
    ):
        raise ProtocolError(errors.KEYFILE_KEY_MISMATCH)
    return private_key
