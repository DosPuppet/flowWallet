"""Vecteurs de l'enveloppe signée : le scénario de démonstration et un cas par cause de refus."""

import hashlib
import json

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import ec

from custody import b64, envelope, objects
from custody.errors import ProtocolError

from .base import (
    DEMO_ACCOUNT_ADDRESS,
    DEMO_RECIPIENT,
    NAMES,
    T0,
    craft,
    edit,
    fixed_id,
    header_bytes,
    private_key,
    pub,
)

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
    signed(
        "cancellation-bruno", "Annulation : bruno retire sa propre transaction.",
        objects.cancellation("bruno", T0 + 2050, intent_hash=h_intent, comment="Erreur de bénéficiaire", ident=fixed_id("cancel-1")),
        "bruno",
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
    refuse("sig-der", "Signature au format DER au lieu du format brut de 64 octets.", edit(good, lambda d: d["signatures"][0].update(signature=b64.encode(bruno.sign(f"{d['signatures'][0]['protected']}.{d['payload']}".encode(), ec.ECDSA(hashes.SHA256(), deterministic_signing=True))))), "ENV_SIG_INVALID")
    refuse("sig-kid-spoofed", "mallory signe en annonçant l'identifiant de la clé de bruno.", craft(payload, [(mallory, header_bytes(bruno, typ))]), "ENV_SIG_INVALID")
