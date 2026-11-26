"""Vecteurs de la forme des objets (docs/PROTOCOL.md, section 6).

Chaque cas est une enveloppe correctement signée dont le contenu est, ou non, conforme à son
type. Le résultat attendu vient du texte du protocole ; « schema » dit ce que le schéma JSON
doit en penser, ce qui permet de vérifier que le lecteur Java et les schémas s'accordent.
"""

import copy
import hashlib

from custody import b64, objects

from .base import T0, fixed_id
from .world import RECIPIENT, World, by_id, encoded, rich_config

H1 = hashlib.sha256(b"un").hexdigest()
H2 = hashlib.sha256(b"deux").hexdigest()
LOW, HIGH = sorted((H1, H2))


def document(keys: dict) -> dict:
    world = World(keys)
    cases = []

    def add(name, description, content, expect, *, schema=None, signer=None):
        """``schema`` : avis attendu du schéma JSON ; par défaut, le même que celui du lecteur."""
        signer = signer or content.get("signer", "bruno")
        cases.append({
            "name": name,
            "description": description,
            "envelope": encoded(world.sign(content, signer)),
            "keys": [world.pub(signer)],
            "expect": expect,
            "schema": (expect == "OK") if schema is None else schema,
        })

    def variant(base, fn):
        content = copy.deepcopy(base)
        fn(content)
        return content

    # --- Objets de référence, un par type ---------------------------------------------------
    config = rich_config(world, "forms", prev=H1)
    approval = objects.config_approval("albert", T0, config_hash=H1, seq=1, ident=fixed_id("forms:approval"))
    enrolment = objects.enrolment("bruno", T0, invitation="INVITATION-0001", keys=[world.pub("bruno")], ident=fixed_id("forms:enrolment"))
    login = objects.login("bruno", T0, aud="http://localhost:8081", challenge=b64.encode(bytes(32)), exp=T0 + 60, ident=fixed_id("forms:login"))
    intent = objects.intent_eth_transfer("bruno", T0, config_hash=H1, account="acc-main", network="local", to=RECIPIENT, amount_wei="250000000000000000", exp=T0 + 3600, ident=fixed_id("forms:intent"))
    validation = objects.validation("chloe", T0, intent_hash=H1, step=2, decision="approve", prev=[LOW, HIGH], ident=fixed_id("forms:validation"))
    send_order = objects.send_order("fanny", T0, intent_hash=H1, validations=[LOW, HIGH], exp=T0 + 600, ident=fixed_id("forms:send"))
    cancellation = objects.cancellation("bruno", T0, intent_hash=H1, ident=fixed_id("forms:cancel"))

    for name, content in [
        ("config", config), ("config-approval", approval), ("enrolment", enrolment), ("login", login),
        ("intent", intent), ("validation", validation), ("send-order", send_order), ("cancellation", cancellation),
    ]:
        add(f"valid-{name}", f"Objet {content['typ']} conforme.", content, "OK")

    # --- Type inconnu ------------------------------------------------------------------------
    add("unknown-type", "Type bien écrit mais inconnu.", variant(intent, lambda c: c.update(typ="custody.transfer")), "OBJ_UNKNOWN_TYPE", schema=None)
    cases[-1]["schema"] = None  # aucun schéma pour un type inconnu

    # --- Champ manquant ----------------------------------------------------------------------
    add("missing-intent-exp", "Intention sans expiration.", variant(intent, lambda c: c.pop("exp")), "OBJ_MISSING_FIELD")
    add("missing-intent-params-to", "Intention sans destinataire.", variant(intent, lambda c: c["params"].pop("to")), "OBJ_MISSING_FIELD")
    add("missing-validation-prev", "Validation sans la liste des validations précédentes.", variant(validation, lambda c: c.pop("prev")), "OBJ_MISSING_FIELD")
    add("missing-config-admins", "Configuration sans administrateurs.", variant(config, lambda c: c.pop("admins")), "OBJ_MISSING_FIELD")
    add("missing-config-step-quorum", "Étape de workflow sans quorum.", variant(config, lambda c: c["workflows"][0]["steps"][0].pop("quorum")), "OBJ_MISSING_FIELD")
    add("missing-config-prev", "Configuration sans le champ prev (il doit être présent, fût-il nul).", variant(config, lambda c: c.pop("prev")), "OBJ_MISSING_FIELD")
    add("missing-send-order-validations", "Ordre d'envoi sans validations citées.", variant(send_order, lambda c: c.pop("validations")), "OBJ_MISSING_FIELD")
    add("missing-cancellation-intent", "Annulation sans intention citée.", variant(cancellation, lambda c: c.pop("intent")), "OBJ_MISSING_FIELD")
    add("missing-key-alg", "Clé sans algorithme.", variant(enrolment, lambda c: c["keys"][0].pop("alg")), "OBJ_MISSING_FIELD")

    # --- Champ inconnu -----------------------------------------------------------------------
    add("unknown-intent-memo", "Intention avec un champ de plus.", variant(intent, lambda c: c.update(memo="urgent")), "OBJ_UNKNOWN_FIELD")
    add("unknown-intent-param-data", "Transfert avec des données d'appel : hors du type eth.transfer.", variant(intent, lambda c: c["params"].update(data="0x")), "OBJ_UNKNOWN_FIELD")
    add("unknown-intent-gas", "Intention qui fixe elle-même les frais.", variant(intent, lambda c: c.update(maxFeePerGasWei="1")), "OBJ_UNKNOWN_FIELD")
    add("unknown-validation-field", "Validation avec un champ de plus.", variant(validation, lambda c: c.update(weight=2)), "OBJ_UNKNOWN_FIELD")
    add("unknown-config-person-role", "Personne avec un rôle déclaré.", variant(config, lambda c: c["users"][0].update(role="admin")), "OBJ_UNKNOWN_FIELD")
    add("unknown-config-root", "Configuration avec un champ de plus.", variant(config, lambda c: c.update(superAdmins=[])), "OBJ_UNKNOWN_FIELD")
    add("unknown-approval-field", "Approbation conditionnelle.", variant(approval, lambda c: c.update(condition="si albert approuve")), "OBJ_UNKNOWN_FIELD")
    add("unknown-key-field", "Clé avec un champ de plus.", variant(enrolment, lambda c: c["keys"][0].update(use="sig")), "OBJ_UNKNOWN_FIELD")

    # --- Champ mal formé ---------------------------------------------------------------------
    def bad(name, description, base, fn, **kwargs):
        add(name, description, variant(base, fn), "OBJ_FIELD_FORMAT", **kwargs)

    bad("format-amount-number", "Montant donné en nombre.", intent, lambda c: c["params"].update(amountWei=25))
    bad("format-amount-zero", "Montant nul.", intent, lambda c: c["params"].update(amountWei="0"))
    bad("format-amount-decimal", "Montant à virgule.", intent, lambda c: c["params"].update(amountWei="0.25"))
    bad("format-amount-leading-zero", "Montant avec un zéro en tête.", intent, lambda c: c["params"].update(amountWei="025"))
    bad("format-amount-negative", "Montant négatif.", intent, lambda c: c["params"].update(amountWei="-1"))
    bad("format-amount-hex", "Montant en hexadécimal.", intent, lambda c: c["params"].update(amountWei="0x10"))
    bad("format-amount-too-long", "Montant de 79 chiffres.", intent, lambda c: c["params"].update(amountWei="1" * 79))
    bad("format-to-checksum", "Destinataire en casse mixte (EIP-55).", intent, lambda c: c["params"].update(to="0x70997970C51812dc3A010C7d01b50e0d17dc79C8"))
    bad("format-to-short", "Destinataire trop court.", intent, lambda c: c["params"].update(to="0x7099"))
    bad("format-to-no-prefix", "Destinataire sans 0x.", intent, lambda c: c["params"].update(to=RECIPIENT[2:]))
    bad("format-kind", "Type d'intention inconnu.", intent, lambda c: c.update(kind="erc20.transfer"))
    bad("format-config-hash-short", "Empreinte trop courte.", intent, lambda c: c.update(config="abc"))
    bad("format-config-hash-uppercase", "Empreinte en majuscules.", intent, lambda c: c.update(config=H1.upper()))
    bad("format-exp-string", "Expiration donnée en chaîne.", intent, lambda c: c.update(exp=str(T0)))
    bad("format-exp-negative", "Expiration négative.", intent, lambda c: c.update(exp=-1))
    bad("format-params-array", "Paramètres donnés en tableau.", intent, lambda c: c.update(params=[]))
    bad("format-account-uppercase", "Identifiant de compte en majuscules.", intent, lambda c: c.update(account="ACC-MAIN"))

    bad("format-step-zero", "Étape 0.", validation, lambda c: c.update(step=0))
    bad("format-step-eleven", "Étape 11 : au-delà du maximum.", validation, lambda c: c.update(step=11))
    bad("format-decision", "Décision inconnue.", validation, lambda c: c.update(decision="abstain"))
    bad("format-prev-unsorted", "Validations précédentes non triées : un même ensemble n'a qu'une écriture.", validation, lambda c: c.update(prev=[HIGH, LOW]), schema=True)
    bad("format-prev-duplicate", "Validation précédente citée deux fois.", validation, lambda c: c.update(prev=[LOW, LOW]))
    bad("format-prev-not-array", "Validations précédentes données en chaîne.", validation, lambda c: c.update(prev=LOW))
    bad("format-prev-bad-hash", "Empreinte mal formée dans la liste.", validation, lambda c: c.update(prev=["abc"]))
    bad("format-comment-too-long", "Commentaire de 501 caractères.", validation, lambda c: c.update(comment="x" * 501))
    bad("format-comment-number", "Commentaire donné en nombre.", validation, lambda c: c.update(comment=1))
    add("valid-comment-500", "Commentaire de 500 caractères, dont des émojis (comptés un par un).", variant(validation, lambda c: c.update(comment="👍" * 500)), "OK")
    add("valid-comment-empty", "Commentaire vide.", variant(validation, lambda c: c.update(comment="")), "OK")

    bad("format-validations-empty", "Ordre d'envoi qui ne cite aucune validation.", send_order, lambda c: c.update(validations=[]))
    bad("format-validations-unsorted", "Validations citées non triées.", send_order, lambda c: c.update(validations=[HIGH, LOW]), schema=True)
    bad("format-approval-seq-zero", "Approbation de la version 0 : elle n'en a pas.", approval, lambda c: c.update(seq=0))
    bad("format-login-challenge", "Défi qui n'est pas du base64url.", login, lambda c: c.update(challenge="a+b="))
    bad("format-login-aud-empty", "Destinataire de la connexion vide.", login, lambda c: c.update(aud=""))
    bad("format-enrolment-no-key", "Enrôlement sans clé.", enrolment, lambda c: c.update(keys=[]))
    bad("format-enrolment-five-keys", "Enrôlement avec cinq clés.", enrolment, lambda c: c.update(keys=c["keys"] * 5))
    bad("format-key-alg", "Algorithme de clé inconnu.", enrolment, lambda c: c["keys"][0].update(alg="ES384"))
    bad("format-key-short", "Clé publique trop courte.", enrolment, lambda c: c["keys"][0].update(pub=c["keys"][0]["pub"][:-4]))
    bad("format-key-compressed", "Clé publique compressée.", enrolment, lambda c: c["keys"][0].update(pub=b64.encode(b"\x02" + bytes(32))))
    bad("format-key-non-canonical", "Clé publique en base64url non canonique.", enrolment, lambda c: c["keys"][0].update(pub=c["keys"][0]["pub"][:-1] + "B"))

    bad("format-config-seq-negative", "Numéro d'ordre négatif.", config, lambda c: c.update(seq=-1))
    bad("format-config-prev-empty", "Version précédente donnée en chaîne vide.", config, lambda c: c.update(prev=""))
    add("valid-config-prev-null", "Version précédente nulle : forme admise (c'est la chaîne qui dit si elle est permise).", variant(config, lambda c: c.update(prev=None)), "OK")
    bad("format-config-quorum-zero", "Quorum des administrateurs nul.", config, lambda c: c.update(adminQuorum=0))
    bad("format-config-no-admin", "Aucun administrateur.", config, lambda c: c.update(admins=[]))
    bad("format-config-name-empty", "Libellé vide.", config, lambda c: c["users"][0].update(name=""))
    bad("format-config-name-too-long", "Libellé de 101 caractères.", config, lambda c: c["users"][0].update(name="x" * 101))
    add("valid-config-name-100", "Libellé de 100 caractères hors du plan de base (comptés un par un).", variant(config, lambda c: c["users"][0].update(name="𝔅" * 100)), "OK")
    bad("format-config-id", "Identifiant de personne avec une espace.", config, lambda c: c["users"][0].update(id="bruno besson"))
    bad("format-config-members-duplicate", "Membre cité deux fois dans un groupe.", config, lambda c: by_id(c["groups"], "grp-a").update(members=["bruno", "bruno"]))
    bad("format-config-chain-id", "Identifiant de réseau nul.", config, lambda c: c["networks"][0].update(chainId=0))
    bad("format-config-fee-number", "Plafond de frais donné en nombre.", config, lambda c: c["networks"][0].update(maxFeePerGasWei=100000000000))
    bad("format-config-address", "Adresse de compte en casse mixte.", config, lambda c: c["accounts"][0].update(address="0x00000000000000000000000000000000000F10A7"))
    bad("format-config-active", "Indicateur d'activité donné en chaîne.", config, lambda c: c["accounts"][0].update(active="true"))
    bad("format-config-no-step", "Workflow sans étape.", config, lambda c: c["workflows"][0].update(steps=[]))
    bad("format-config-eleven-steps", "Workflow de onze étapes.", config, lambda c: c["workflows"][0].update(steps=c["workflows"][0]["steps"][:1] * 11))
    bad("format-config-step-quorum-zero", "Étape au quorum nul.", config, lambda c: c["workflows"][0]["steps"][0].update(quorum=0))
    bad("format-config-intent-kind", "Workflow pour un type d'intention inconnu.", config, lambda c: c["workflows"][0].update(intentKind="erc20.transfer"))
    bad("format-config-lifetime-short", "Durée de vie maximale de 59 secondes.", config, lambda c: c.update(maxIntentLifetime=59))
    bad("format-config-lifetime-long", "Durée de vie maximale de plus de 30 jours.", config, lambda c: c.update(maxIntentLifetime=2_592_001))
    bad("format-config-groups-object", "Groupes donnés en objet.", config, lambda c: c.update(groups={}))

    return {
        "description": "Forme des objets : « envelope » est une enveloppe correctement signée ; « expect » vaut OK ou le code de refus du lecteur d'objets ; « schema » dit si le schéma JSON du type doit accepter le contenu (null : pas de schéma).",
        "cases": cases,
    }
