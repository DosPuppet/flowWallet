"""Ce dont tous les producteurs de vecteurs ont besoin : clés de test, enveloppes fabriquées à la main."""

import hashlib
import json
from pathlib import Path

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.asymmetric.utils import decode_dss_signature

from custody import b64, envelope

ROOT = Path(__file__).resolve().parent.parent.parent
VECTORS = ROOT / "protocol" / "vectors"

T0 = 1_795_000_000  # instant fixe des vecteurs (novembre 2026)
PERSONAS = [
    # Scénario de démonstration du plan
    "alice", "albert", "bruno", "chloe", "david", "emma", "fanny",
    # Hors configuration, et seconde clé de bruno
    "mallory", "bruno2",
    # Personnages supplémentaires des vecteurs de règles (lot 1)
    "anna", "basile", "clara", "eric", "felix", "zoe",
]
NAMES = {
    "alice": "Alice Arnaud",
    "albert": "Albert Aubry",
    "bruno": "Bruno Besson",
    "chloe": "Chloé Carré",
    "david": "David Dumas",
    "emma": "Emma Étienne",
    "fanny": "Fanny Faure",
    "anna": "Anna Adam",
    "basile": "Basile Blanc",
    "clara": "Clara Colin",
    "eric": "Éric Évrard",
    "felix": "Félix Fabre",
    "zoe": "Zoé Zeller",
    "mallory": "Mallory",
}
# Adresse du compte de démonstration : fixe, sans clé connue (la vraie viendra du HSM simulé).
DEMO_ACCOUNT_ADDRESS = "0x00000000000000000000000000000000000f10a7"
DEMO_RECIPIENT = "0x70997970c51812dc3a010c7d01b50e0d17dc79c8"


ACCOUNT_KEY_REFS = ("hsm-key-1", "hsm-key-2", "hsm-key-3")


def account_keys() -> dict:
    """Clés secp256k1 des comptes de test, par référence dans le HSM.

    Elles sont dérivées d'un texte public : n'importe qui peut les recalculer. Elles ne servent
    qu'à donner aux comptes des vecteurs une adresse que le HSM de test sait signer.
    """
    from eth_account import Account

    keys = {}
    for key_ref in ACCOUNT_KEY_REFS:
        private_key = hashlib.sha256(f"flowWallet account key {key_ref}".encode()).digest()
        account = Account.from_key(private_key)
        keys[key_ref] = {
            "privateKey": private_key.hex(),
            "publicKey": "04" + account._key_obj.public_key.to_bytes().hex(),
            "address": account.address.lower(),
        }
    return keys


def fixed_id(name: str) -> str:
    """Identifiant d'objet stable d'une génération à l'autre."""
    return b64.encode(hashlib.sha256(name.encode()).digest()[:16])


def load_or_create_keys() -> dict:
    path = VECTORS / "keys.json"
    if path.exists():
        stored = json.loads(path.read_text(encoding="utf-8"))
    else:
        stored = {
            "description": "Clés de test ES256 (P-256). Publiques : elles ne protègent rien.",
            "personas": {},
        }
    for persona in PERSONAS:
        if persona not in stored["personas"]:
            key = ec.generate_private_key(ec.SECP256R1())
            pkcs8 = key.private_bytes(
                serialization.Encoding.DER,
                serialization.PrivateFormat.PKCS8,
                serialization.NoEncryption(),
            )
            stored["personas"][persona] = envelope.public_entry(key) | {"pkcs8": b64.encode(pkcs8)}
    stored["accounts"] = account_keys()
    path.write_text(json.dumps(stored, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return stored


def private_key(keys: dict, persona: str) -> ec.EllipticCurvePrivateKey:
    return serialization.load_der_private_key(b64.decode(keys["personas"][persona]["pkcs8"]), None)


def pub(keys: dict, persona: str) -> dict:
    entry = keys["personas"][persona]
    return {"alg": entry["alg"], "pub": entry["pub"]}


def header_bytes(key, typ: str, **override) -> bytes:
    header = {"alg": "ES256", "kid": envelope.kid_of(envelope.public_entry(key)["pub"]), "typ": typ}
    header.update(override)
    return json.dumps(header, separators=(",", ":")).encode()


def raw_signature(key, protected_b64: str, payload_b64: str) -> bytes:
    der = key.sign(f"{protected_b64}.{payload_b64}".encode("ascii"), ec.ECDSA(hashes.SHA256(), deterministic_signing=True))
    r, s = decode_dss_signature(der)
    return r.to_bytes(32, "big") + s.to_bytes(32, "big")


def craft(payload_bytes: bytes, signers: list, *, payload_b64: str | None = None) -> bytes:
    """Enveloppe dont chaque partie peut être forcée.

    ``signers`` : liste de ``(clé, octets de l'en-tête protégé)`` ; la signature est toujours
    juste par rapport à ce qui est écrit, sauf modification ultérieure par l'appelant.
    """
    payload_b64 = payload_b64 or b64.encode(payload_bytes)
    entries = []
    for key, protected in signers:
        protected_b64 = b64.encode(protected)
        entries.append(
            {
                "protected": protected_b64,
                "signature": b64.encode(raw_signature(key, protected_b64, payload_b64)),
            }
        )
    return json.dumps({"payload": payload_b64, "signatures": entries}, separators=(",", ":")).encode()


def edit(envelope_bytes: bytes, fn) -> bytes:
    document = json.loads(envelope_bytes)
    fn(document)
    return json.dumps(document, separators=(",", ":")).encode()


def content_hash(envelope_bytes: bytes) -> str:
    """Empreinte du contenu d'une enveloppe : SHA-256 des octets que « payload » encode."""
    return hashlib.sha256(b64.decode(json.loads(envelope_bytes)["payload"])).hexdigest()


def write(name: str, document: dict) -> None:
    path = VECTORS / name
    path.write_text(json.dumps(document, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"{path.relative_to(ROOT)} : {len(document['cases'])} cas")


def previous_cases(name: str, producer: str) -> list:
    path = VECTORS / name
    if not path.exists():
        return []
    return [c for c in json.loads(path.read_text(encoding="utf-8"))["cases"] if c["producer"] == producer]
