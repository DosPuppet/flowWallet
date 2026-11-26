"""Produit les vecteurs de test communs aux trois langages, dans ``protocol/vectors/``.

Usage (depuis la racine du dépôt, après ``source ./env.sh``) ::

    python tools/gen_vectors.py              # vecteurs produits par Python
    python tools/gen_vectors.py --java       # ajoute ou remplace ceux produits par Java
    python tools/gen_vectors.py --chromium   # ajoute ou remplace ceux produits dans Chromium

Les clés de test de ``keys.json`` sont créées une fois puis conservées. Les signatures ECDSA
sont aléatoires : régénérer change les signatures, pas les contenus. Les vecteurs produits par
un langage que l'on ne régénère pas sont repris du fichier existant.

Ces clés sont publiques et ne protègent rien : elles ne servent qu'aux tests.
"""

import argparse
import json
import hashlib
import sys
import unicodedata
from pathlib import Path

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.asymmetric.utils import decode_dss_signature
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

sys.path.insert(0, str(Path(__file__).resolve().parent))

from custody import b64, envelope, keyfile, objects, strictjson  # noqa: E402
from custody.errors import ProtocolError  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
VECTORS = ROOT / "protocol" / "vectors"

T0 = 1_795_000_000  # instant fixe des vecteurs (novembre 2026)
PERSONAS = ["alice", "albert", "bruno", "chloe", "david", "emma", "fanny", "mallory", "bruno2"]
NAMES = {
    "alice": "Alice Arnaud",
    "albert": "Albert Aubry",
    "bruno": "Bruno Besson",
    "chloe": "Chloé Carré",
    "david": "David Dumas",
    "emma": "Emma Étienne",
    "fanny": "Fanny Faure",
}
# Adresse du compte de démonstration : fixe, sans clé connue (la vraie viendra du HSM simulé).
DEMO_ACCOUNT_ADDRESS = "0x00000000000000000000000000000000000f10a7"
DEMO_RECIPIENT = "0x70997970c51812dc3a010c7d01b50e0d17dc79c8"


def fixed_id(name: str) -> str:
    """Identifiant d'objet stable d'une génération à l'autre."""
    return b64.encode(hashlib.sha256(name.encode()).digest()[:16])


# --- Clés de test ----------------------------------------------------------------------------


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
    path.write_text(json.dumps(stored, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return stored


def private_key(keys: dict, persona: str) -> ec.EllipticCurvePrivateKey:
    return serialization.load_der_private_key(b64.decode(keys["personas"][persona]["pkcs8"]), None)


def pub(keys: dict, persona: str) -> dict:
    entry = keys["personas"][persona]
    return {"alg": entry["alg"], "pub": entry["pub"]}


# --- Enveloppes fabriquées à la main, pour les cas de refus -----------------------------------


def header_bytes(key, typ: str, **override) -> bytes:
    header = {"alg": "ES256", "kid": envelope.kid_of(envelope.public_entry(key)["pub"]), "typ": typ}
    header.update(override)
    return json.dumps(header, separators=(",", ":")).encode()


def raw_signature(key, protected_b64: str, payload_b64: str) -> bytes:
    der = key.sign(f"{protected_b64}.{payload_b64}".encode("ascii"), ec.ECDSA(hashes.SHA256()))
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


# --- Cas -------------------------------------------------------------------------------------


class Cases:
    def __init__(self):
        self.items = []

    def add(self, name, description, envelope_bytes, keys, expect, expected_typ=None, producer="python"):
        case = {
            "name": name,
            "producer": producer,
            "description": description,
            "envelope": b64.encode(envelope_bytes),
            "keys": keys,
            "expectedTyp": expected_typ,
            "expect": expect,
        }
        try:
            case["contentHash"] = envelope.parse(envelope_bytes).content_hash
        except ProtocolError:
            pass
        # Garde-fou : l'implémentation Python doit déjà rendre le résultat annoncé.
        try:
            envelope.open_envelope(envelope_bytes, keys, expected_typ)
            actual = "OK"
        except ProtocolError as exc:
            actual = exc.code
        if actual != expect:
            raise SystemExit(f"vecteur {name} : attendu {expect}, obtenu {actual}")
        self.items.append(case)


def demo_scenario(keys: dict, cases: Cases) -> dict:
    """Le scénario de démonstration du plan, objet par objet. Rend les contenus utiles ailleurs."""

    def person(persona):
        return {"id": persona, "name": NAMES[persona], "keys": [pub(keys, persona)]}

    def signed(name, description, content, persona, **encoding):
        payload = objects.encode(content, **encoding)
        data = envelope.sign(payload, [private_key(keys, persona)])
        cases.add(name, description, data, [pub(keys, persona)], "OK", content["typ"])
        return hashlib.sha256(payload).hexdigest()

    admins = [person("alice"), person("albert")]
    config_v0 = objects.config(
        "alice", T0, seq=0, prev=None, admin_quorum=2, admins=admins, users=[], groups=[],
        networks=[], accounts=[], workflows=[], max_intent_lifetime=86_400, ident=fixed_id("config-v0"),
    )
    h_v0 = signed("config-v0", "Version initiale de la configuration : deux administrateurs, ni compte ni workflow. Son empreinte est l'ancre de confiance.", config_v0, "alice")

    config_v1 = objects.config(
        "alice", T0 + 600, seq=1, prev=h_v0, admin_quorum=2, admins=admins,
        users=[person(p) for p in ("bruno", "chloe", "david", "emma", "fanny")],
        groups=[
            {"id": "grp-a", "name": "Groupe A — initiateurs", "members": ["bruno"]},
            {"id": "grp-b", "name": "Groupe B", "members": ["chloe"]},
            {"id": "grp-c", "name": "Groupe C", "members": ["david", "emma"]},
            {"id": "grp-send", "name": "Envoi", "members": ["fanny"]},
        ],
        networks=[
            {
                "id": "local",
                "name": "Nœud Ethereum local",
                "chainId": 31337,
                "maxFeePerGasWei": "100000000000",
                "maxPriorityFeePerGasWei": "2000000000",
            }
        ],
        accounts=[
            {
                "id": "acc-main",
                "name": "Compte principal",
                "network": "local",
                "address": DEMO_ACCOUNT_ADDRESS,
                "keyRef": "hsm-key-demo-1",
                "active": True,
            }
        ],
        workflows=[
            {
                "id": "wf-main",
                "name": "Transfert standard",
                "account": "acc-main",
                "intentKind": "eth.transfer",
                "initiatorGroup": "grp-a",
                "steps": [{"group": "grp-b", "quorum": 1}, {"group": "grp-c", "quorum": 2}],
                "senderGroup": "grp-send",
            }
        ],
        max_intent_lifetime=86_400,
        ident=fixed_id("config-v1"),
    )
    h_v1 = signed("config-v1", "Version 1 : utilisateurs, groupes, réseau, compte et workflow A×1 → B×1 → C×2 → envoi. Cite la version initiale.", config_v1, "alice")

    for admin in ("alice", "albert"):
        signed(
            f"config-v1-approval-{admin}",
            f"Approbation de la version 1 par {admin}, administrateur de la version initiale.",
            objects.config_approval(admin, T0 + 700, config_hash=h_v1, seq=1, ident=fixed_id(f"approval-{admin}")),
            admin,
        )

    signed(
        "login-bruno", "Connexion de bruno par défi signé.",
        objects.login("bruno", T0 + 1000, aud="http://localhost:8081", challenge=b64.encode(hashlib.sha256(b"challenge").digest()), exp=T0 + 1060, ident=fixed_id("login-bruno")),
        "bruno",
    )
    signed(
        "enrolment-bruno", "Demande d'enrôlement de bruno : sa clé prouve qu'elle est détenue.",
        objects.enrolment("bruno", T0 + 100, invitation="INVITATION-DEMO-0001", keys=[pub(keys, "bruno")], ident=fixed_id("enrolment-bruno")),
        "bruno",
    )

    intent = objects.intent_eth_transfer(
        "bruno", T0 + 2000, config_hash=h_v1, account="acc-main", network="local",
        to=DEMO_RECIPIENT, amount_wei="250000000000000000", exp=T0 + 2000 + 3600, ident=fixed_id("intent-1"),
    )
    h_intent = signed("intent-bruno", "Intention : bruno demande un transfert de 0,25 ETH depuis le compte principal.", intent, "bruno")

    h_step1 = signed(
        "validation-step1-chloe", "Étape 1 (groupe B, quorum 1) : chloé valide. Première étape : aucune validation précédente à citer.",
        objects.validation("chloe", T0 + 2100, intent_hash=h_intent, step=1, decision="approve", prev=[], ident=fixed_id("val-1-chloe")),
        "chloe",
    )
    h_step2 = [
        signed(
            f"validation-step2-{who}", f"Étape 2 (groupe C, quorum 2) : {who} valide en citant la validation de l'étape 1.",
            objects.validation(who, T0 + 2200, intent_hash=h_intent, step=2, decision="approve", prev=[h_step1], ident=fixed_id(f"val-2-{who}")),
            who,
        )
        for who in ("david", "emma")
    ]
    signed(
        "send-order-fanny", "Ordre d'envoi : fanny cite les deux validations de la dernière étape.",
        objects.send_order("fanny", T0 + 2300, intent_hash=h_intent, validations=h_step2, exp=T0 + 2300 + 600, ident=fixed_id("send-1")),
        "fanny",
    )

    # Mêmes règles, autre mise en forme : il n'y a pas de forme canonique, seuls les octets signés comptent.
    signed(
        "validation-reject-chloe-pretty", "Rejet signé, contenu indenté et accents échappés (\\u00e9) : accepté tel quel, sans remise en forme.",
        objects.validation("chloe", T0 + 2100, intent_hash=h_intent, step=1, decision="reject", prev=[], comment="Bénéficiaire non reconnu — à vérifier", ident=fixed_id("val-1-chloe-reject")),
        "chloe", pretty=True, ascii_only=True,
    )
    signed(
        "validation-comment-utf8", "Validation avec un commentaire en UTF-8 non échappé, émoji compris.",
        objects.validation("chloe", T0 + 2100, intent_hash=h_intent, step=1, decision="approve", prev=[], comment="Vérifié avec le bénéficiaire ✅ 👍", ident=fixed_id("val-1-chloe-utf8")),
        "chloe",
    )
    return {"intent": intent, "h_intent": h_intent, "h_v1": h_v1}


def refusal_cases(keys: dict, cases: Cases, demo: dict) -> None:
    bruno, mallory, bruno2 = (private_key(keys, p) for p in ("bruno", "mallory", "bruno2"))
    k_bruno, k_bruno2 = pub(keys, "bruno"), pub(keys, "bruno2")
    typ = "custody.intent"
    payload = objects.encode(demo["intent"])
    good = craft(payload, [(bruno, header_bytes(bruno, typ))])

    def refuse(name, description, data, expect, key_list=None, expected_typ=None):
        cases.add(name, description, data, [k_bruno] if key_list is None else key_list, expect, expected_typ)

    def with_payload(name, description, content_bytes, expect):
        refuse(name, description, craft(content_bytes, [(bruno, header_bytes(bruno, typ))]), expect)

    def content(**changes):
        value = dict(demo["intent"])
        for key, item in changes.items():
            if item is ...:
                del value[key]
            else:
                value[key] = item
        return objects.encode(value)

    # Deux clés pour un signataire : préfigure ECDSA + ML-DSA.
    two = craft(payload, [(bruno, header_bytes(bruno, typ)), (bruno2, header_bytes(bruno2, typ))])
    cases.add("two-keys", "Signataire à deux clés inscrites : les deux ont signé.", two, [k_bruno, k_bruno2], "OK", typ)

    # ENV_MALFORMED
    refuse("malformed-not-json", "L'enveloppe n'est pas du JSON.", b"eyJhbGciOiJFUzI1NiJ9.e30.AAAA", "ENV_MALFORMED")
    refuse("malformed-array", "L'enveloppe est un tableau.", b"[" + good + b"]", "ENV_MALFORMED")
    refuse("malformed-duplicate-member", "Le membre payload figure deux fois.", good[:-1] + b',"payload":"e30"}', "ENV_MALFORMED")
    refuse("malformed-unprotected-header", "Un en-tête non protégé (header) est ajouté à une signature : réservé, refusé en version 1.", edit(good, lambda d: d["signatures"][0].update(header={"kid": "x"})), "ENV_MALFORMED")
    refuse("malformed-extra-member", "Membre inconnu à la racine de l'enveloppe.", edit(good, lambda d: d.update(comment="x")), "ENV_MALFORMED")
    refuse("malformed-no-signature", "Liste de signatures vide : un dossier fabriqué sans signature d'utilisateur.", edit(good, lambda d: d.update(signatures=[])), "ENV_MALFORMED")
    refuse("malformed-too-many-signatures", "Cinq signatures : au-delà du maximum.", edit(good, lambda d: d.update(signatures=d["signatures"] * 5)), "ENV_MALFORMED")
    refuse("malformed-payload-not-string", "Le contenu est donné en objet JSON au lieu de base64url.", edit(good, lambda d: d.update(payload=demo["intent"])), "ENV_MALFORMED")
    refuse("malformed-compact-jws", "Sérialisation plate de JWS (protected et signature à la racine).", edit(good, lambda d: (d.update(d["signatures"][0]), d.pop("signatures"))), "ENV_MALFORMED")

    # ENV_BASE64
    refuse("base64-padding", "Contenu en base64url avec remplissage « = ».", edit(craft(payload + b" ", [(bruno, header_bytes(bruno, typ))]), lambda d: d.update(payload=d["payload"] + "=" * (-len(d["payload"]) % 4))), "ENV_BASE64")
    refuse("base64-standard-alphabet", "Signature en base64 classique (« + » et « / »).", edit(good, lambda d: d["signatures"][0].update(signature="+/" + d["signatures"][0]["signature"][2:])), "ENV_BASE64")
    refuse("base64-non-canonical", "Signature dont les bits de fin ne sont pas nuls.", edit(good, lambda d: d["signatures"][0].update(signature=d["signatures"][0]["signature"][:-1] + "B")), "ENV_BASE64")

    # ENV_PAYLOAD_JSON
    with_payload("payload-duplicate-key", "Contenu avec une clé en double (deux montants).", payload[:-1] + b',"exp":1}', "ENV_PAYLOAD_JSON")
    with_payload("payload-float", "Contenu avec un nombre flottant.", payload.replace(b'"v":1', b'"v":1.0'), "ENV_PAYLOAD_JSON")
    with_payload("payload-array", "Le contenu est un tableau.", b"[" + payload + b"]", "ENV_PAYLOAD_JSON")
    with_payload("payload-invalid-utf8", "Contenu en UTF-8 invalide.", payload.replace(b"bruno", b"brun\xff"), "ENV_PAYLOAD_JSON")
    with_payload("payload-bom", "Contenu précédé d'une marque d'ordre des octets.", b"\xef\xbb\xbf" + payload, "ENV_PAYLOAD_JSON")
    with_payload("payload-trailing", "Texte après l'objet du contenu.", payload + b"{}", "ENV_PAYLOAD_JSON")

    # ENV_PAYLOAD_FIELDS
    with_payload("fields-missing-typ", "Contenu sans type.", content(typ=...), "ENV_PAYLOAD_FIELDS")
    with_payload("fields-foreign-typ", "Type hors de la famille custody.", content(typ="JWT"), "ENV_PAYLOAD_FIELDS")
    with_payload("fields-version-2", "Version de format inconnue.", content(v=2), "ENV_PAYLOAD_FIELDS")
    with_payload("fields-version-string", "Version donnée en chaîne.", content(v="1"), "ENV_PAYLOAD_FIELDS")
    with_payload("fields-short-id", "Identifiant trop court.", content(id="AAAA"), "ENV_PAYLOAD_FIELDS")
    with_payload("fields-non-canonical-id", "Identifiant de la bonne longueur mais non canonique en base64url.", content(id="A" * 21 + "B"), "ENV_PAYLOAD_FIELDS")
    with_payload("fields-signer-uppercase", "Signataire avec une majuscule.", content(signer="Bruno"), "ENV_PAYLOAD_FIELDS")
    with_payload("fields-missing-signer", "Contenu sans signataire.", content(signer=...), "ENV_PAYLOAD_FIELDS")
    with_payload("fields-iat-string", "Date de création donnée en chaîne.", content(iat="1795002000"), "ENV_PAYLOAD_FIELDS")
    with_payload("fields-iat-negative", "Date de création négative.", content(iat=-1), "ENV_PAYLOAD_FIELDS")
    with_payload("fields-v-boolean", "Version donnée en booléen.", content(v=True), "ENV_PAYLOAD_FIELDS")

    # ENV_HEADER
    refuse("header-not-json", "En-tête protégé qui n'est pas du JSON.", craft(payload, [(bruno, b"ES256")]), "ENV_HEADER")
    refuse("header-extra-member", "En-tête protégé avec un membre de plus (crit).", craft(payload, [(bruno, header_bytes(bruno, typ, crit=["b64"]))]), "ENV_HEADER")
    refuse("header-missing-kid", "En-tête protégé sans identifiant de clé.", craft(payload, [(bruno, b'{"alg":"ES256","typ":"custody.intent"}')]), "ENV_HEADER")
    refuse("header-kid-uppercase", "Identifiant de clé en majuscules.", craft(payload, [(bruno, header_bytes(bruno, typ, kid=envelope.kid_of(k_bruno["pub"]).upper()))]), "ENV_HEADER")
    refuse("header-duplicate-alg", "En-tête protégé avec deux algorithmes.", craft(payload, [(bruno, header_bytes(bruno, typ)[:-1] + b',"alg":"none"}')]), "ENV_HEADER")
    refuse("header-jwk-embedded", "En-tête protégé qui apporte sa propre clé (jwk) : la clé ne vient jamais de l'objet.", craft(payload, [(bruno, header_bytes(bruno, typ, jwk={"kty": "EC"}))]), "ENV_HEADER")

    # ENV_ALG
    for alg in ("none", "HS256", "ES384", "es256"):
        refuse(f"alg-{alg}", f"Algorithme « {alg} » : refusé.", craft(payload, [(bruno, header_bytes(bruno, typ, alg=alg))]), "ENV_ALG")

    # ENV_TYPE_MISMATCH
    refuse("type-mismatch", "L'en-tête protégé annonce une validation, le contenu est une intention.", craft(payload, [(bruno, header_bytes(bruno, "custody.validation"))]), "ENV_TYPE_MISMATCH")

    # ENV_SIG_DUPLICATE
    refuse("sig-duplicate", "La même clé signe deux fois pour simuler deux signataires.", craft(payload, [(bruno, header_bytes(bruno, typ))] * 2), "ENV_SIG_DUPLICATE")

    # ENV_TYPE_UNEXPECTED
    refuse("type-unexpected", "Une intention valide est présentée là où une validation est attendue.", good, "ENV_TYPE_UNEXPECTED", expected_typ="custody.validation")

    # ENV_KEY_INVALID
    off_curve = {"alg": "ES256", "pub": b64.encode(b"\x04" + b"\x01" * 64)}
    refuse("key-off-curve", "La clé fournie n'est pas un point de la courbe P-256.", good, "ENV_KEY_INVALID", key_list=[off_curve])
    refuse("key-compressed", "Clé publique compressée (33 octets) : seul le point non compressé est admis.", good, "ENV_KEY_INVALID", key_list=[{"alg": "ES256", "pub": b64.encode(b"\x02" + b64.decode(k_bruno["pub"])[1:33])}])

    # ENV_KEY_UNKNOWN
    forged = craft(payload, [(mallory, header_bytes(mallory, typ))])
    refuse("key-unknown", "mallory signe un contenu qui se dit de bruno : sa clé n'est pas inscrite pour bruno.", forged, "ENV_KEY_UNKNOWN")
    refuse("key-extra-signature", "bruno signe, et une clé non inscrite ajoute sa signature.", craft(payload, [(bruno, header_bytes(bruno, typ)), (mallory, header_bytes(mallory, typ))]), "ENV_KEY_UNKNOWN")
    refuse("no-registered-key", "Aucune clé inscrite pour le signataire.", good, "ENV_KEY_UNKNOWN", key_list=[])

    # ENV_ALG_MISMATCH
    refuse("alg-mismatch", "La clé est inscrite pour un autre algorithme que celui de l'en-tête.", good, "ENV_ALG_MISMATCH", key_list=[{"alg": "ML-DSA-65", "pub": k_bruno["pub"]}])

    # ENV_KEY_MISSING
    refuse("key-missing", "Le signataire a deux clés inscrites, une seule a signé.", good, "ENV_KEY_MISSING", key_list=[k_bruno, k_bruno2])

    # ENV_SIG_INVALID
    richer = content(params=demo["intent"]["params"] | {"amountWei": "950000000000000000"})
    refuse("sig-payload-modified", "Le montant est modifié après la signature.", edit(good, lambda d: d.update(payload=b64.encode(richer))), "ENV_SIG_INVALID")
    other = craft(content(id=fixed_id("intent-2")), [(bruno, header_bytes(bruno, typ))])
    refuse("sig-replayed", "La signature d'une autre intention de bruno est recollée sur celle-ci.", edit(good, lambda d: d.update(signatures=json.loads(other)["signatures"])), "ENV_SIG_INVALID")
    refuse("sig-header-swapped", "L'en-tête protégé est remplacé après la signature (même type, autres octets).", edit(good, lambda d: d["signatures"][0].update(protected=b64.encode(header_bytes(bruno, typ) + b" "))), "ENV_SIG_INVALID")
    refuse("sig-truncated", "Signature de 63 octets.", edit(good, lambda d: d["signatures"][0].update(signature=b64.encode(b64.decode(d["signatures"][0]["signature"])[:63]))), "ENV_SIG_INVALID")
    refuse("sig-zero", "Signature nulle (r = s = 0).", edit(good, lambda d: d["signatures"][0].update(signature=b64.encode(bytes(64)))), "ENV_SIG_INVALID")
    refuse("sig-der", "Signature au format DER au lieu du format brut de 64 octets.", edit(good, lambda d: d["signatures"][0].update(signature=b64.encode(bruno.sign(f"{d['signatures'][0]['protected']}.{d['payload']}".encode(), ec.ECDSA(hashes.SHA256()))))), "ENV_SIG_INVALID")
    refuse("sig-kid-spoofed", "mallory signe en annonçant l'identifiant de la clé de bruno.", craft(payload, [(mallory, header_bytes(bruno, typ))]), "ENV_SIG_INVALID")


def strict_json_cases() -> list:
    cases = []

    def accept(name, text, expect, *, write_expect=True):
        data = text if isinstance(text, bytes) else text.encode("utf-8")
        assert strictjson.loads(data) == expect, name
        case = {"name": name, "input": b64.encode(data), "accept": True}
        if write_expect:
            case["expect"] = expect
        cases.append(case)

    def refuse(name, text):
        data = text if isinstance(text, bytes) else text.encode("utf-8")
        try:
            strictjson.loads(data)
        except strictjson.StrictJsonError:
            cases.append({"name": name, "input": b64.encode(data), "accept": False})
            return
        raise SystemExit(f"strict-json {name} : accepté par Python")

    accept("empty-object", "{}", {})
    accept("empty-array", "[]", [])
    accept("whitespace", ' \t\r\n{ "a" : [ 1 , 2 ] , "b" : { } } \n', {"a": [1, 2], "b": {}})
    accept("literals", '{"t":true,"f":false,"n":null}', {"t": True, "f": False, "n": None})
    accept("integers", '{"zero":0,"neg":-12,"max":9007199254740991,"min":-9007199254740991}', {"zero": 0, "neg": -12, "max": 9007199254740991, "min": -9007199254740991})
    accept("escapes", r'{"s":"\"\\\/\b\f\n\r\téé"}', {"s": "\"\\/\b\f\n\r\téé"})
    accept("utf8-raw", '{"s":"Chloé ✅ 👍"}', {"s": "Chloé ✅ 👍"})
    accept("surrogate-pair-escaped", r'{"s":"👍"}', {"s": "👍"})
    accept("empty-key", '{"":1}', {"": 1})
    accept("del-character", '{"s":"\x7f"}', {"s": "\x7f"})
    accept("line-separator-raw", '{"s":" "}', {"s": " "})
    accept("top-level-string", '"abc"', "abc")
    accept("top-level-integer", "42", 42)
    accept("nfc-and-nfd-are-distinct-keys", '{"é":1,"é":2}', {"é": 1, "é": 2})
    nested = []
    for _ in range(31):
        nested = [nested]
    # Sans valeur attendue : elle dépasserait la profondeur admise dans ce fichier lui-même.
    accept("depth-32", "[" * 32 + "]" * 32, nested, write_expect=False)
    accept("key-order-kept", '{"b":1,"a":2}', {"b": 1, "a": 2})

    refuse("empty", "")
    refuse("only-whitespace", "  ")
    refuse("duplicate-key", '{"a":1,"a":2}')
    refuse("duplicate-key-same-value", '{"a":1,"a":1}')
    refuse("duplicate-key-escaped", r'{"a":1,"a":2}')
    refuse("duplicate-key-nested", '{"x":{"a":1,"a":2}}')
    refuse("float", '{"a":1.5}')
    refuse("float-integral", '{"a":1.0}')
    refuse("exponent", '{"a":1e3}')
    refuse("exponent-upper", '{"a":1E3}')
    refuse("negative-zero", '{"a":-0}')
    refuse("leading-zero", '{"a":01}')
    refuse("plus-sign", '{"a":+1}')
    refuse("minus-alone", '{"a":-}')
    refuse("hex-number", '{"a":0x10}')
    refuse("too-large", '{"a":9007199254740992}')
    refuse("too-small", '{"a":-9007199254740992}')
    refuse("huge", '{"a":' + "9" * 400 + "}")
    refuse("nan", '{"a":NaN}')
    refuse("infinity", '{"a":Infinity}')
    refuse("negative-infinity", '{"a":-Infinity}')
    refuse("trailing-comma-object", '{"a":1,}')
    refuse("trailing-comma-array", "[1,]")
    refuse("missing-comma", '{"a":1 "b":2}')
    refuse("missing-colon", '{"a" 1}')
    refuse("missing-value", '{"a":}')
    refuse("single-quotes", "{'a':1}")
    refuse("unquoted-key", "{a:1}")
    refuse("comment", '{"a":1} // fin')
    refuse("comment-inside", '{/* x */"a":1}')
    refuse("trailing-text", '{"a":1} x')
    refuse("two-values", "{}{}")
    refuse("unterminated-object", '{"a":1')
    refuse("unterminated-array", "[1,2")
    refuse("unterminated-string", '{"a":"x}')
    refuse("control-character", '{"a":"x\ny"}')
    refuse("tab-in-string", '{"a":"x\ty"}')
    refuse("invalid-escape", r'{"a":"\x41"}')
    refuse("short-unicode-escape", r'{"a":"\u00e"}')
    refuse("unicode-escape-sign", r'{"a":"\u+0e9"}')
    refuse("unicode-escape-space", r'{"a":"\u 0e9"}')
    refuse("lone-high-surrogate", r'{"a":"\ud83d"}')
    refuse("lone-low-surrogate", r'{"a":"\udc4d"}')
    refuse("reversed-surrogates", r'{"a":"\udc4d\ud83d"}')
    refuse("lone-surrogate-in-key", r'{"\ud83d":1}')
    refuse("invalid-utf8", b'{"a":"\xff"}')
    refuse("overlong-utf8", b'{"a":"\xc0\xaf"}')
    refuse("utf8-encoded-surrogate", b'{"a":"\xed\xa0\x80"}')
    refuse("truncated-utf8", b'{"a":"\xe2\x82"}')
    refuse("bom", b"\xef\xbb\xbf{}")
    refuse("utf16", '{"a":1}'.encode("utf-16"))
    refuse("nul-byte-after", b"{}\x00")
    refuse("form-feed-whitespace", "\f{}")
    refuse("no-break-space-whitespace", " {}")
    refuse("depth-33", "[" * 33 + "]" * 33)
    refuse("depth-33-objects", '{"a":' * 33 + "1" + "}" * 33)
    refuse("depth-10000", "[" * 10000 + "]" * 10000)
    refuse("literal-uppercase", '{"a":TRUE}')
    refuse("literal-truncated", '{"a":nul}')
    refuse("undefined", '{"a":undefined}')
    return cases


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

    good = keyfile.create(bruno, password)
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
    add("weak-kdf", "Fichier chiffré correctement, mais avec 1 000 itérations seulement.", keyfile.create(bruno, password, iterations=1_000), password, "KEYFILE_WEAK_KDF")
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


def eip1559_cases() -> dict:
    """Transactions EIP-1559 signées par eth-account : la référence indépendante de web3j.

    eth-account signe de façon déterministe (RFC 6979) : ces vecteurs sont stables.
    """
    from eth_account import Account
    from eth_account.typed_transactions import TypedTransaction
    from eth_utils import to_checksum_address

    order = 0xFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141
    private_key = hashlib.sha256(b"flowWallet eip1559 test key").digest()
    account = Account.from_key(private_key)
    cases = []

    def add(name, description, *, chain_id=31337, nonce=0, tip=10**9, max_fee=3 * 10**9, value=25 * 10**16):
        fields = {
            "type": 2, "chainId": chain_id, "nonce": nonce, "maxPriorityFeePerGas": tip,
            "maxFeePerGas": max_fee, "gas": 21000, "to": to_checksum_address(DEMO_RECIPIENT),
            "value": value, "data": b"", "accessList": [],
        }
        signed = account.sign_transaction(fields)
        assert signed.s <= order // 2
        cases.append({
            "name": name,
            "description": description,
            "chainId": chain_id,
            "nonce": str(nonce),
            "maxPriorityFeePerGas": str(tip),
            "maxFeePerGas": str(max_fee),
            "gasLimit": "21000",
            "to": DEMO_RECIPIENT,
            "valueWei": str(value),
            "digest": TypedTransaction.from_dict(fields).hash().hex(),
            "signature": (signed.r.to_bytes(32, "big") + signed.s.to_bytes(32, "big")).hex(),
            "signatureHighS": (signed.r.to_bytes(32, "big") + (order - signed.s).to_bytes(32, "big")).hex(),
            "yParity": signed.v,
            "rawTransaction": signed.raw_transaction.hex(),
            "hash": signed.hash.hex(),
        })

    add("local-first", "Premier transfert sur le nœud local : 0,25 ETH.")
    add("local-nonce-7", "Nonce 7, frais plus élevés.", nonce=7, tip=2 * 10**9, max_fee=90 * 10**9)
    add("sepolia", "Même transfert sur Sepolia (chainId 11155111).", chain_id=11155111, nonce=3)
    add("zero-value", "Montant nul.", value=0)
    add("large-value", "Montant de 1 000 000 ETH.", value=10**24)
    # Nonces choisis pour que r, puis s, commencent par un octet nul : le remplissage à 32 octets compte.
    add("short-r", "r commence par un octet nul.", nonce=194)
    add("short-s", "s commence par un octet nul.", nonce=246)
    assert cases[-2]["signature"].startswith("00") and cases[-1]["signature"][64:].startswith("00")

    return {
        "description": "Transferts EIP-1559 signés par eth-account. « signature » est r || s en hexadécimal ; « signatureHighS » est la même signature avec s dans la moitié haute, telle qu'un HSM peut la rendre. Clé de test publique : elle ne protège rien.",
        "privateKey": private_key.hex(),
        "publicKey": "04" + account._key_obj.public_key.to_bytes().hex(),
        "address": account.address.lower(),
        "cases": cases,
    }


def write(name: str, document: dict) -> None:
    path = VECTORS / name
    path.write_text(json.dumps(document, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"{path.relative_to(ROOT)} : {len(document['cases'])} cas")


def previous_cases(name: str, producer: str) -> list:
    path = VECTORS / name
    if not path.exists():
        return []
    return [c for c in json.loads(path.read_text(encoding="utf-8"))["cases"] if c["producer"] == producer]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--java", action="store_true", help="régénère les vecteurs produits par Java")
    parser.add_argument("--chromium", action="store_true", help="régénère les vecteurs produits dans Chromium")
    args = parser.parse_args()

    VECTORS.mkdir(parents=True, exist_ok=True)
    keys = load_or_create_keys()

    cases = Cases()
    demo = demo_scenario(keys, cases)
    refusal_cases(keys, cases, demo)
    envelope_cases = cases.items
    key_cases = keyfile_cases(keys)
    intent_payload = objects.encode(demo["intent"])

    if args.java:
        from proof.java_tool import JavaTool

        tool = JavaTool()
        data = tool.sign(intent_payload, keys["personas"]["bruno"]["pkcs8"], keys["personas"]["bruno"]["pub"])
        java = Cases()
        java.add("java-intent", "Intention signée par le JDK (outil de test Java).", data, [pub(keys, "bruno")], "OK", "custody.intent", producer="java")
        envelope_cases += java.items
    else:
        envelope_cases += previous_cases("envelopes.json", "java")

    if args.chromium:
        from proof.chromium import ChromiumHarness

        with ChromiumHarness() as harness:
            signed = harness.call("generateAndSign", {"payload": b64.encode(intent_payload)})
            chromium = Cases()
            chromium.add("chromium-intent", "Intention signée dans Chromium par une clé WebCrypto non extractible.", b64.decode(signed["envelope"]), [signed["key"]], "OK", "custody.intent", producer="chromium")
            envelope_cases += chromium.items
            password = "Mot de passe du navigateur — été 2026"
            created = harness.call("createKeyFile", {"password": password})
            data = b64.decode(created["keyfile"])
            opened = keyfile.open_keyfile(data, password)
            key_cases.append({"name": "chromium", "producer": "chromium", "description": "Fichier produit dans Chromium par WebCrypto.", "keyfile": created["keyfile"], "password": password, "expect": "OK", "pub": envelope.public_entry(opened)["pub"]})
    else:
        envelope_cases += previous_cases("envelopes.json", "chromium")
        key_cases += previous_cases("keyfiles.json", "chromium")

    write("strict-json.json", {"description": "Lecture JSON stricte : « input » est le texte en base64url ; « expect », s'il est présent, est la valeur attendue.", "cases": strict_json_cases()})
    write("envelopes.json", {"description": "Enveloppes signées : « envelope » est le texte de l'enveloppe en base64url ; « keys » sont les clés inscrites pour le signataire ; « expect » vaut OK ou le code de refus.", "cases": envelope_cases})
    write("eip1559.json", eip1559_cases())
    write("keyfiles.json", {"description": "Fichiers de clé : « keyfile » est le texte du fichier en base64url ; « expect » vaut OK ou le code de refus.", "cases": key_cases})


if __name__ == "__main__":
    main()
