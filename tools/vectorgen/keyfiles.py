"""Vecteurs du fichier de clé."""

import hashlib
import json
import unicodedata

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from custody import b64, envelope, keyfile
from custody.errors import ProtocolError

from .base import private_key

def keyfile_cases(keys: dict) -> list:
    cases = []
    bruno, chloe = private_key(keys, "bruno"), private_key(keys, "chloe")
    password = "Clé de démonstration n°1"

    def add(name, description, data, pwd, expect, producer="python"):
        try:
            key = keyfile.open_keyfile(data, pwd)
            actual = "OK"
        except ProtocolError as exc:
            key, actual = None, exc.code
        if actual != expect:
            raise SystemExit(f"fichier de clé {name} : attendu {expect}, obtenu {actual}")
        case = {"name": name, "producer": producer, "description": description, "keyfile": b64.encode(data), "password": pwd, "expect": expect}
        if key is not None:
            case["pub"] = envelope.public_entry(key)["pub"]
        cases.append(case)

    def edit_file(data, fn):
        document = json.loads(data)
        fn(document)
        return json.dumps(document, indent=2).encode()

    # Sel et vecteur d'initialisation fixes : ces fichiers ne protègent rien, et les vecteurs restent stables.
    salt, iv = hashlib.sha256(b"sel des vecteurs").digest()[:16], hashlib.sha256(b"iv des vecteurs").digest()[:12]
    good = keyfile.create(bruno, password, salt=salt, iv=iv)
    add("python", "Fichier produit par Python.", good, password, "OK")
    add("password-nfd", "Même fichier, mot de passe saisi en forme décomposée (NFD) : normalisé, donc accepté.", good, unicodedata.normalize("NFD", password), "OK")
    add("wrong-password", "Mauvais mot de passe.", good, "Clé de démonstration n°2", "KEYFILE_DECRYPT")
    add("empty-password", "Mot de passe vide.", good, "", "KEYFILE_DECRYPT")

    def flip(document):
        raw = bytearray(b64.decode(document["ciphertext"]))
        raw[10] ^= 1
        document["ciphertext"] = b64.encode(bytes(raw))

    add("tampered-ciphertext", "Un bit du chiffré est modifié.", edit_file(good, flip), password, "KEYFILE_DECRYPT")
    other_pub = envelope.public_entry(chloe)["pub"]
    add("pub-swapped", "La clé publique en clair est remplacée par une autre : elle est liée au chiffré.", edit_file(good, lambda d: d.update(pub=other_pub)), password, "KEYFILE_DECRYPT")
    add("iterations-changed", "Le nombre d'itérations est modifié.", edit_file(good, lambda d: d["kdf"].update(iterations=600_001)), password, "KEYFILE_DECRYPT")
    add("weak-kdf", "Fichier chiffré correctement, mais avec 1 000 itérations seulement.", keyfile.create(bruno, password, iterations=1_000, salt=salt, iv=iv), password, "KEYFILE_WEAK_KDF")
    add("kdf-too-costly", "Nombre d'itérations démesuré : refusé avant tout calcul.", edit_file(good, lambda d: d["kdf"].update(iterations=2_000_000_000)), password, "KEYFILE_WEAK_KDF")
    add("unsupported-kdf", "Dérivation inconnue.", edit_file(good, lambda d: d["kdf"].update(name="scrypt")), password, "KEYFILE_UNSUPPORTED")
    add("unsupported-cipher", "Chiffrement inconnu.", edit_file(good, lambda d: d["cipher"].update(name="AES-256-CBC")), password, "KEYFILE_UNSUPPORTED")
    add("unsupported-version", "Version de format inconnue.", edit_file(good, lambda d: d.update(v=2)), password, "KEYFILE_UNSUPPORTED")
    add("unsupported-alg", "Algorithme de clé inconnu.", edit_file(good, lambda d: d.update(alg="ES384")), password, "KEYFILE_UNSUPPORTED")
    add("extra-member", "Membre inconnu.", edit_file(good, lambda d: d.update(label="bruno")), password, "KEYFILE_MALFORMED")
    add("missing-member", "Membre manquant.", edit_file(good, lambda d: d.pop("cipher")), password, "KEYFILE_MALFORMED")
    add("wrong-typ", "Ce n'est pas un fichier de clé.", edit_file(good, lambda d: d.update(typ="custody.intent")), password, "KEYFILE_MALFORMED")
    add("not-json", "Le fichier n'est pas du JSON.", b"-----BEGIN PRIVATE KEY-----", password, "KEYFILE_MALFORMED")
    add("short-iv", "Vecteur d'initialisation trop court.", edit_file(good, lambda d: d["cipher"].update(iv=b64.encode(bytes(8)))), password, "KEYFILE_MALFORMED")
    add("iterations-string", "Nombre d'itérations donné en chaîne.", edit_file(good, lambda d: d["kdf"].update(iterations="600000")), password, "KEYFILE_MALFORMED")

    # La clé chiffrée n'est pas celle qu'annonce le fichier : fabriqué en chiffrant la clé de
    # chloé sous l'en-tête de bruno.
    document = json.loads(good)
    salt, iv = b64.decode(document["kdf"]["salt"]), b64.decode(document["cipher"]["iv"])
    pkcs8 = chloe.private_bytes(serialization.Encoding.DER, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
    aes = AESGCM(keyfile._derive(password, salt, document["kdf"]["iterations"]))
    document["ciphertext"] = b64.encode(aes.encrypt(iv, pkcs8, keyfile._aad("ES256", document["pub"])))
    add("key-mismatch", "La clé privée chiffrée n'est pas celle de la clé publique annoncée.", json.dumps(document, indent=2).encode(), password, "KEYFILE_KEY_MISMATCH")
    return cases
