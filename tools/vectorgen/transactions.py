"""Vecteurs des règles d'une transaction (docs/PROTOCOL.md, section 7.2).

Cinq sortes de cas, selon ce que l'on présente aux règles :

- ``dossier`` : un dossier d'autorisation complet, comme la passerelle le reçoit ;
- ``intent`` : une intention seule, à sa création ;
- ``validation`` : une validation candidate, après des validations déjà admises ;
- ``cancellation`` : une annulation ;
- ``progress`` : l'avancement attendu après des validations admises.

Les chaînes de configuration sont nommées et partagées entre les cas.
"""

import hashlib
import json

from custody import b64, objects

from .base import T0, content_hash, fixed_id
from .world import RECIPIENT, Chain, World, by_id, encoded

OTHER_HASH = hashlib.sha256(b"autre objet").hexdigest()
IAT = T0 + 2000          # création de l'intention
NOW = T0 + 2500          # instant auquel les règles sont appliquées
LIFETIME = 3600


class Tx:
    """Une transaction en construction : l'intention, puis ce que l'on signe à sa suite."""

    def __init__(self, world: World, case: str, config_hash: str, creator: str = "bruno", signed_by: str | None = None, **changes):
        self.world, self.case = world, case
        content = objects.intent_eth_transfer(
            creator, IAT, config_hash=config_hash, account="acc-main", network="local",
            to=RECIPIENT, amount_wei="250000000000000000", exp=IAT + LIFETIME, ident=fixed_id(f"{case}:intent"),
        )
        params = changes.pop("params", None)
        content.update(changes)
        if params:
            content["params"] = content["params"] | params
        self.content = content
        self.intent = world.sign(content, signed_by or creator)
        self.hash = content_hash(self.intent)
        self.by_step: dict[int, list] = {}

    def validation(self, who: str, step: int, *, decision: str = "approve", prev=None, intent_hash=None, signed_by=None, record=True, tag: str = "", comment=None) -> bytes:
        """Validation de ``who`` ; ``prev`` est calculé à partir des validations déjà construites."""
        if prev is None:
            prev = [content_hash(item) for item in self.by_step.get(step - 1, [])]
        content = objects.validation(
            who, IAT + 100 * step, intent_hash=intent_hash or self.hash, step=step, decision=decision,
            prev=prev, comment=comment, ident=fixed_id(f"{self.case}:validation:{step}:{who}{tag}"),
        )
        data = self.world.sign(content, signed_by or who)
        if record:
            self.by_step.setdefault(step, []).append(data)
        return data

    def nominal_validations(self, step1=("chloe",), step2=("david", "emma")) -> list:
        return [self.validation(who, 1) for who in step1] + [self.validation(who, 2) for who in step2]

    def send_order(self, who: str = "fanny", *, validations=None, intent_hash=None, exp=NOW + 300, signed_by=None) -> bytes:
        if validations is None:
            last = max(self.by_step) if self.by_step else 0
            validations = [content_hash(item) for item in self.by_step.get(last, [])]
        content = objects.send_order(
            who, IAT + 300, intent_hash=intent_hash or self.hash, validations=validations, exp=exp,
            ident=fixed_id(f"{self.case}:send:{who}"),
        )
        return self.world.sign(content, signed_by or who)

    def cancellation(self, who: str = "bruno", *, intent_hash=None, signed_by=None) -> bytes:
        content = objects.cancellation(who, IAT + 50, intent_hash=intent_hash or self.hash, ident=fixed_id(f"{self.case}:cancel:{who}"))
        return self.world.sign(content, signed_by or who)


def tamper(envelope_bytes: bytes, before: bytes, after: bytes) -> bytes:
    """Modifie le contenu d'une enveloppe sans toucher aux signatures."""
    document = json.loads(envelope_bytes)
    payload = b64.decode(document["payload"])
    assert before in payload
    document["payload"] = b64.encode(payload.replace(before, after))
    return json.dumps(document).encode()


def document(keys: dict) -> dict:
    world = World(keys)
    chains: dict[str, Chain] = {}
    cases = []

    def chain(name: str, mutate_v2=None, v2: bool = False) -> Chain:
        """Chaîne nommée : version 0, version de test, et au besoin une version 2 modifiée."""
        if name not in chains:
            # Même version initiale et même version 1 pour toutes les chaînes : elles ont donc la même
            # ancre, et ne diffèrent que par leur version 2. Une passerelle réglée sur cette ancre
            # peut ainsi les rejouer toutes.
            built = Chain(world, "tx").add_rich()
            if mutate_v2 or v2:
                built.add_rich(mutate_v2)
            chains[name] = built
        return chains[name]

    base = chain("base")
    v1 = base.hashes[1]

    def add(kind, name, description, expect, tx: Tx, *, chain_name="base", now=NOW, **fields):
        case = {"name": name, "kind": kind, "description": description, "chain": chain_name, "now": now, "intent": encoded(tx.intent)}
        for key, value in fields.items():
            case[key] = [encoded(item) for item in value] if isinstance(value, list) else (encoded(value) if isinstance(value, bytes) else value)
        case["expect"] = expect
        cases.append(case)

    def dossier(name, description, expect, tx: Tx, validations: list, send_order: bytes, **kwargs):
        add("dossier", name, description, expect, tx, validations=validations, sendOrder=send_order, **kwargs)

    def nominal(case: str, **kwargs):
        """Transaction nominale : bruno crée, chloe valide, david et emma valident, fanny envoie."""
        tx = Tx(world, case, v1, **kwargs)
        return tx, tx.nominal_validations(), tx.send_order()

    # =========================================================================================
    # Dossier complet
    # =========================================================================================
    tx, validations, order = nominal("d-ok")
    dossier("ok-nominal", "bruno crée, chloe valide l'étape 1, david et emma l'étape 2, fanny envoie.", "OK", tx, validations, order)
    dossier("ok-validations-in-any-order", "Les validations sont données dans le désordre : seul leur contenu compte.", "OK", tx, validations[::-1], order)

    tx = Tx(world, "d-ok-others", v1, creator="basile")
    validations = tx.nominal_validations(step1=("clara",), step2=("eric", "david"))
    dossier("ok-other-people", "basile crée, clara valide, eric et david valident, felix envoie.", "OK", tx, validations, tx.send_order("felix"))

    # --- Intention -----------------------------------------------------------------------------
    def bad_intent(name, description, expect, **kwargs):
        """Même défaut présenté seul (à la création) et dans un dossier par ailleurs complet."""
        now = kwargs.pop("now", NOW)
        tx = Tx(world, f"i-{name}", kwargs.pop("config_hash", v1), **kwargs)
        add("intent", f"intent-{name}", description, expect, tx, now=now)
        dossier(f"dossier-{name}", description + " (dans un dossier complet)", expect, tx, tx.nominal_validations(), tx.send_order(exp=now + 300), now=now)

    bad_intent("config-unknown", "L'intention cite une version qui n'est pas dans la chaîne.", "TX_CONFIG_UNKNOWN", config_hash=OTHER_HASH)
    bad_intent("config-initial", "L'intention cite la version initiale, où bruno n'existe pas encore.", "TX_SIGNER_UNKNOWN", config_hash=base.hashes[0])
    bad_intent("signer-admin", "Une administratrice crée une intention.", "TX_SIGNER_UNKNOWN", creator="alice")
    bad_intent("signer-outsider", "Une personne hors configuration crée une intention.", "TX_SIGNER_UNKNOWN", creator="mallory")
    bad_intent("forged", "L'intention se dit de bruno mais est signée par une autre clé.", "ENV_KEY_UNKNOWN", signed_by="mallory")
    bad_intent("account-unknown", "Le compte n'existe pas.", "TX_ACCOUNT_UNKNOWN", account="acc-ghost")
    bad_intent("no-workflow", "Le compte n'a pas de workflow : il n'émet rien.", "TX_NO_WORKFLOW", account="acc-idle")
    bad_intent("network-mismatch", "L'intention vise Sepolia, le compte est sur le réseau local.", "TX_NETWORK_MISMATCH", params={"network": "sepolia"})
    bad_intent("creator-not-initiator", "chloe, qui n'est pas du groupe initiateur, crée une intention.", "TX_CREATOR_NOT_INITIATOR", creator="chloe")
    bad_intent("account-inactive", "Le compte est inactif.", "TX_ACCOUNT_INACTIVE", account="acc-frozen")
    bad_intent("from-future", "L'intention est datée de plus de cinq minutes dans le futur.", "TX_INTENT_NOT_YET_VALID", iat=NOW + 301, exp=NOW + 301 + LIFETIME)
    bad_intent("lifetime-too-long", "L'intention vit une seconde de plus que le maximum (24 h).", "TX_INTENT_LIFETIME", exp=IAT + 86_401)
    bad_intent("lifetime-zero", "L'intention expire à l'instant où elle est créée.", "TX_INTENT_LIFETIME", exp=IAT)
    bad_intent("lifetime-negative", "L'intention expire avant d'être créée.", "TX_INTENT_LIFETIME", exp=IAT - 1)
    bad_intent("expired", "L'intention est expirée.", "TX_INTENT_EXPIRED", now=IAT + LIFETIME)
    bad_intent("unknown-field", "L'intention porte un champ de plus, signé avec le reste.", "OBJ_UNKNOWN_FIELD", priority="high")

    add("intent", "intent-ok", "Intention conforme, à sa création.", "OK", Tx(world, "i-ok", v1))
    add("intent", "intent-ok-clock-skew", "Intention datée de cinq minutes dans le futur : toléré.", "OK", Tx(world, "i-skew", v1, iat=NOW + 300, exp=NOW + 300 + LIFETIME))
    add("intent", "intent-ok-max-lifetime", "Intention qui vit exactement le maximum.", "OK", Tx(world, "i-max", v1, exp=IAT + 86_400))
    add("intent", "intent-ok-last-second", "Dernière seconde avant l'expiration.", "OK", Tx(world, "i-last", v1), now=IAT + LIFETIME - 1)

    tx = Tx(world, "i-tampered", v1)
    tx.intent = tamper(tx.intent, b"250000000000000000", b"950000000000000000")
    add("intent", "intent-amount-modified", "Le montant est modifié après la signature.", "ENV_SIG_INVALID", tx)

    tx, validations, order = nominal("d-swap")
    other = Tx(world, "d-swap-other", v1, params={"amountWei": "950000000000000000"})
    tx.intent = other.intent
    dossier("intent-replaced-after-validations", "Une autre intention de bruno, d'un montant plus élevé, est glissée à la place de celle qui a été validée.", "TX_VALIDATION_WRONG_INTENT", tx, validations, order)

    tx, validations, order = nominal("d-type")
    tx.intent = validations[0]
    dossier("intent-is-a-validation", "Une validation est présentée à la place de l'intention.", "ENV_TYPE_UNEXPECTED", tx, validations, order)

    tx, validations, order = nominal("d-nosig")
    document_ = json.loads(tx.intent)
    document_["signatures"] = []
    tx.intent = json.dumps(document_).encode()
    dossier("intent-without-signature", "Dossier fabriqué par le serveur : l'intention n'a aucune signature.", "ENV_MALFORMED", tx, validations, order)

    # --- Validations ---------------------------------------------------------------------------
    tx, validations, order = nominal("d-v-other")
    foreign = Tx(world, "d-v-other-2", v1)
    replayed = foreign.validation("chloe", 1)
    dossier("validation-of-another-transaction", "La validation de chloe vient d'une autre transaction.", "TX_VALIDATION_WRONG_INTENT", tx, [replayed] + validations[1:], order)

    tx, validations, order = nominal("d-v-step3")
    extra = tx.validation("david", 3, record=False, tag="-3")
    dossier("validation-step-unknown", "Une validation porte sur une étape 3 qui n'existe pas.", "TX_STEP_UNKNOWN", tx, validations + [extra], order)

    tx = Tx(world, "d-v-admin", v1)
    validations = [tx.validation("albert", 1)] + [tx.validation(who, 2) for who in ("david", "emma")]
    dossier("validation-by-admin", "Un administrateur valide une étape.", "TX_SIGNER_UNKNOWN", tx, validations, tx.send_order())

    tx = Tx(world, "d-v-forged", v1)
    validations = [tx.validation("chloe", 1, signed_by="mallory")] + [tx.validation(who, 2) for who in ("david", "emma")]
    dossier("validation-forged", "Une validation se dit de chloe mais est signée par une autre clé.", "ENV_KEY_UNKNOWN", tx, validations, tx.send_order())

    tx = Tx(world, "d-v-tampered", v1)
    validations = tx.nominal_validations()
    validations[1] = tamper(validations[1], b'"decision":"approve"', b'"decision":"approve","comment":"ok"')
    dossier("validation-modified", "Une validation est modifiée après sa signature.", "ENV_SIG_INVALID", tx, validations, tx.send_order())

    tx = Tx(world, "d-v-group1", v1)
    validations = [tx.validation("david", 1)] + [tx.validation(who, 2) for who in ("emma", "eric")]
    dossier("validator-not-in-group-step-1", "david, qui n'est pas du groupe de l'étape 1, la valide.", "TX_VALIDATOR_NOT_IN_GROUP", tx, validations, tx.send_order())

    tx = Tx(world, "d-v-group2", v1)
    validations = [tx.validation("clara", 1)] + [tx.validation(who, 2) for who in ("david", "chloe")]
    dossier("validator-not-in-group-step-2", "chloe, qui n'est pas du groupe de l'étape 2, la valide.", "TX_VALIDATOR_NOT_IN_GROUP", tx, validations, tx.send_order())

    tx, validations, order = nominal("d-v-dup")
    dossier("validation-duplicate", "La même validation figure deux fois pour atteindre le quorum.", "TX_VALIDATION_DUPLICATE", tx, validations[:2] + [validations[1]], order)

    tx = Tx(world, "d-v-reject", v1)
    validations = [tx.validation("chloe", 1, decision="reject", record=False)] + [tx.validation("clara", 1)] + [tx.validation(who, 2) for who in ("david", "emma")]
    dossier("rejected", "chloe a rejeté l'étape 1 ; le dossier est présenté quand même avec la validation de clara.", "TX_REJECTED", tx, validations, tx.send_order())

    tx = Tx(world, "d-q-none", v1)
    dossier("quorum-no-validation", "Aucune validation.", "TX_QUORUM_NOT_MET", tx, [], tx.send_order(validations=[OTHER_HASH]))

    tx = Tx(world, "d-q-step1", v1)
    validations = [tx.validation(who, 2, prev=[]) for who in ("david", "emma")]
    dossier("quorum-step-1-missing", "L'étape 1 n'a aucune validation.", "TX_QUORUM_NOT_MET", tx, validations, tx.send_order())

    tx = Tx(world, "d-q-step2", v1)
    validations = [tx.validation("chloe", 1), tx.validation("david", 2)]
    dossier("quorum-step-2-short", "L'étape 2 n'a qu'une validation pour un quorum de deux.", "TX_QUORUM_NOT_MET", tx, validations, tx.send_order())

    tx = Tx(world, "d-q-over1", v1)
    validations = [tx.validation("chloe", 1), tx.validation("clara", 1)]
    step1 = [content_hash(validations[0])]
    validations += [tx.validation(who, 2, prev=step1) for who in ("david", "emma")]
    dossier("quorum-step-1-exceeded", "Deux validations à l'étape 1 pour un quorum de un.", "TX_QUORUM_EXCEEDED", tx, validations, tx.send_order())

    tx = Tx(world, "d-q-over2", v1)
    validations = tx.nominal_validations(step2=("david", "emma", "eric"))
    dossier("quorum-step-2-exceeded", "Trois validations à l'étape 2 pour un quorum de deux.", "TX_QUORUM_EXCEEDED", tx, validations, tx.send_order())

    tx = Tx(world, "d-o-empty", v1)
    validations = [tx.validation("chloe", 1)] + [tx.validation(who, 2, prev=[]) for who in ("david", "emma")]
    dossier("order-step-2-cites-nothing", "Les validations de l'étape 2 ne citent pas celle de l'étape 1 : elles ont pu être signées avant.", "TX_STEP_ORDER", tx, validations, tx.send_order())

    tx = Tx(world, "d-o-other", v1)
    by_clara = tx.validation("clara", 1, record=False)
    validations = [tx.validation("chloe", 1)] + [tx.validation(who, 2, prev=[content_hash(by_clara)]) for who in ("david", "emma")]
    dossier("order-step-2-cites-another-validation", "Les validations de l'étape 2 citent une validation de l'étape 1 qui n'est pas celle du dossier.", "TX_STEP_ORDER", tx, validations, tx.send_order())

    tx = Tx(world, "d-o-first", v1)
    validations = [tx.validation("chloe", 1, prev=[OTHER_HASH])]
    validations += [tx.validation(who, 2) for who in ("david", "emma")]
    dossier("order-step-1-cites-something", "La validation de l'étape 1 cite une validation précédente qui ne peut pas exister.", "TX_STEP_ORDER", tx, validations, tx.send_order())

    tx = Tx(world, "d-o-split", v1)
    validations = [tx.validation("chloe", 1)]
    validations += [tx.validation("david", 2), tx.validation("emma", 2, prev=[])]
    dossier("order-step-2-disagree", "Les deux validations de l'étape 2 ne citent pas le même ensemble.", "TX_STEP_ORDER", tx, validations, tx.send_order())

    tx, validations, order = nominal("d-v-type")
    login = world.sign(objects.login("chloe", IAT, aud="http://localhost:8081", challenge="AAAA", exp=IAT + 60, ident=fixed_id("d-v-type:login")))
    dossier("validation-is-a-login", "Une réponse de connexion de chloe est présentée comme sa validation.", "ENV_TYPE_UNEXPECTED", tx, [login] + validations[1:], order)

    # --- Ordre d'envoi -------------------------------------------------------------------------
    tx, validations, _ = nominal("d-s-intent")
    dossier("send-order-other-intent", "L'ordre d'envoi porte sur une autre intention.", "TX_SEND_ORDER_WRONG_INTENT", tx, validations, tx.send_order(intent_hash=OTHER_HASH))
    tx, validations, _ = nominal("d-s-step1")
    dossier("send-order-cites-step-1", "L'ordre d'envoi cite la validation de l'étape 1 au lieu de celles de la dernière étape.", "TX_SEND_ORDER_WRONG_VALIDATIONS", tx, validations, tx.send_order(validations=[content_hash(validations[0])]))
    tx, validations, _ = nominal("d-s-partial")
    dossier("send-order-cites-one-of-two", "L'ordre d'envoi ne cite qu'une des deux validations de la dernière étape.", "TX_SEND_ORDER_WRONG_VALIDATIONS", tx, validations, tx.send_order(validations=[content_hash(validations[1])]))
    tx, validations, _ = nominal("d-s-admin")
    dossier("send-order-by-admin", "Un administrateur donne l'ordre d'envoi.", "TX_SIGNER_UNKNOWN", tx, validations, tx.send_order("albert"))
    tx, validations, _ = nominal("d-s-forged")
    dossier("send-order-forged", "L'ordre d'envoi se dit de fanny mais est signé par une autre clé.", "ENV_KEY_UNKNOWN", tx, validations, tx.send_order(signed_by="mallory"))
    tx, validations, _ = nominal("d-s-group")
    dossier("sender-not-in-group", "clara, qui n'est pas du groupe d'envoi, donne l'ordre.", "TX_SENDER_NOT_IN_GROUP", tx, validations, tx.send_order("clara"))
    tx, validations, _ = nominal("d-s-expired")
    dossier("send-order-expired", "L'ordre d'envoi est expiré.", "TX_SEND_ORDER_EXPIRED", tx, validations, tx.send_order(exp=NOW))
    tx, validations, _ = nominal("d-s-type")
    dossier("send-order-is-a-validation", "Une validation est présentée comme ordre d'envoi.", "ENV_TYPE_UNEXPECTED", tx, validations, validations[2])

    # --- Personnes distinctes ------------------------------------------------------------------
    tx = Tx(world, "d-p-creator-validates", v1, creator="basile")
    validations = [tx.validation("basile", 1)] + [tx.validation(who, 2) for who in ("david", "emma")]
    dossier("creator-validates", "basile crée la transaction puis valide l'étape 1.", "TX_CREATOR_VALIDATES", tx, validations, tx.send_order())

    tx = Tx(world, "d-p-creator-sends", v1, creator="fanny")
    dossier("creator-sends", "fanny crée la transaction puis donne l'ordre d'envoi.", "TX_CREATOR_SENDS", tx, tx.nominal_validations(), tx.send_order("fanny"))

    tx = Tx(world, "d-p-two-steps", v1)
    validations = [tx.validation("clara", 1)] + [tx.validation(who, 2) for who in ("clara", "david")]
    dossier("person-validates-two-steps", "clara valide l'étape 1 puis l'étape 2.", "TX_PERSON_REPEATED", tx, validations, tx.send_order())

    tx = Tx(world, "d-p-twice", v1)
    validations = [tx.validation("chloe", 1), tx.validation("david", 2), tx.validation("david", 2, tag="-bis")]
    dossier("person-validates-twice", "david signe deux validations différentes de l'étape 2 pour faire le quorum à lui seul.", "TX_PERSON_REPEATED", tx, validations, tx.send_order())

    tx = Tx(world, "d-p-validator-sends", v1)
    validations = tx.nominal_validations(step2=("david", "eric"))
    dossier("validator-sends", "eric valide l'étape 2 puis donne l'ordre d'envoi.", "TX_PERSON_REPEATED", tx, validations, tx.send_order("eric"))

    # --- Configuration modifiée depuis la création (contrôle 8) ---------------------------------
    def changed(name, description, expect, mutate):
        """Dossier nominal jugé selon la version 1, alors qu'une version 2 est courante."""
        built = chain(name, mutate, v2=True)
        tx = Tx(world, f"c-{name}", built.hashes[1])
        dossier(f"changed-{name}", description, expect, tx, tx.nominal_validations(), tx.send_order(), chain_name=name)

    def cosmetic(content):
        by_id(content["groups"], "grp-c")["name"] = "Direction générale"
        by_id(content["accounts"], "acc-main")["name"] = "Compte courant"
        by_id(content["users"], "bruno")["name"] = "Bruno B."
        content["networks"][0]["maxFeePerGasWei"] = "50000000000"
        content["users"].append(world.person("zoe"))
        by_id(content["accounts"], "acc-idle")["active"] = False

    changed("cosmetic", "La version 2 change des libellés, un plafond de frais, un autre compte et ajoute une personne : rien de ce qui touche la transaction.", "OK", cosmetic)
    changed("account-deactivated", "Le compte a été désactivé.", "TX_CONFIG_CHANGED_ACCOUNT", lambda c: by_id(c["accounts"], "acc-main").update(active=False))
    changed("account-key", "La clé du compte dans le HSM a changé.", "TX_CONFIG_CHANGED_ACCOUNT", lambda c: by_id(c["accounts"], "acc-main").update(keyRef="hsm-key-9"))

    def account_removed(content):
        content["accounts"] = [a for a in content["accounts"] if a["id"] != "acc-main"]
        content["workflows"] = [w for w in content["workflows"] if w["account"] != "acc-main"]

    changed("account-removed", "Le compte a été retiré.", "TX_CONFIG_CHANGED_ACCOUNT", account_removed)
    changed("network-chain-id", "Le réseau du compte désigne maintenant une autre chaîne.", "TX_CONFIG_CHANGED_NETWORK", lambda c: c["networks"][0].update(chainId=1))
    changed("workflow-quorum", "Le quorum de l'étape 2 est passé de deux à trois.", "TX_CONFIG_CHANGED_WORKFLOW", lambda c: by_id(c["workflows"], "wf-main")["steps"][1].update(quorum=3))
    changed("workflow-removed", "Le workflow du compte a été retiré.", "TX_CONFIG_CHANGED_WORKFLOW", lambda c: c.update(workflows=[w for w in c["workflows"] if w["id"] != "wf-main"]))
    changed("workflow-sender-group", "Le groupe d'envoi du workflow a changé.", "TX_CONFIG_CHANGED_WORKFLOW", lambda c: by_id(c["workflows"], "wf-main").update(senderGroup="grp-a"))

    def remove_user(who):
        def mutate(content):
            content["users"] = [u for u in content["users"] if u["id"] != who]
            for group in content["groups"]:
                group["members"] = [m for m in group["members"] if m != who]
        return mutate

    changed("user-removed", "emma, qui a validé l'étape 2, a été retirée de la configuration.", "TX_CONFIG_CHANGED_USER", remove_user("emma"))
    changed("key-replaced", "La clé de bruno, le créateur, a été remplacée.", "TX_CONFIG_CHANGED_KEY", lambda c: by_id(c["users"], "bruno").update(keys=[world.pub("bruno2")]))
    changed("key-added", "chloe a reçu une seconde clé depuis sa validation.", "TX_CONFIG_CHANGED_KEY", lambda c: by_id(c["users"], "chloe").update(keys=[world.pub("chloe"), world.pub("mallory")]))
    changed("group-member-added", "felix a rejoint le groupe de l'étape 2.", "TX_CONFIG_CHANGED_GROUP", lambda c: by_id(c["groups"], "grp-c")["members"].append("felix"))
    changed("group-member-removed", "eric, qui n'a pas agi sur la transaction, a quitté le groupe de l'étape 2.", "TX_CONFIG_CHANGED_GROUP", lambda c: by_id(c["groups"], "grp-c")["members"].remove("eric"))

    built = chain("cosmetic")
    tx = Tx(world, "c-current", built.hashes[2])
    dossier("ok-cites-current-version", "L'intention cite la version 2, qui est la courante.", "OK", tx, tx.nominal_validations(), tx.send_order(), chain_name="cosmetic")

    # =========================================================================================
    # Validation candidate, après des validations admises (serveur de workflows)
    # =========================================================================================
    def candidate(name, description, expect, tx: Tx, accepted: list, item: bytes, **kwargs):
        add("validation", name, description, expect, tx, accepted=accepted, candidate=item, **kwargs)

    tx = Tx(world, "v-ok", v1)
    first = tx.validation("chloe", 1)
    second = tx.validation("david", 2)
    third = tx.validation("emma", 2)
    candidate("validation-ok-step-1", "Première validation de l'étape 1.", "OK", tx, [], first)
    candidate("validation-ok-step-2-first", "Première validation de l'étape 2.", "OK", tx, [first], second)
    candidate("validation-ok-step-2-second", "Seconde validation de l'étape 2 : elle atteint le quorum.", "OK", tx, [first, second], third)
    candidate("validation-ok-reject", "Rejet signé de l'étape en cours.", "OK", tx, [first, second], tx.validation("eric", 2, decision="reject", record=False, tag="-reject", comment="Montant inhabituel"))
    candidate("validation-already-validated", "Toutes les étapes ont leur quorum : une validation de plus est refusée.", "TX_ALREADY_VALIDATED", tx, [first, second, third], tx.validation("eric", 2, record=False, tag="-late"))
    candidate("validation-duplicate-admission", "La validation de david est présentée une seconde fois.", "TX_VALIDATION_DUPLICATE", tx, [first, second], second)
    candidate("validation-step-not-reached", "david valide l'étape 2 alors que l'étape 1 est en cours.", "TX_STEP_NOT_CURRENT", tx, [], second)
    candidate("validation-step-passed", "clara valide l'étape 1 alors qu'elle a déjà son quorum.", "TX_STEP_NOT_CURRENT", tx, [first], tx.validation("clara", 1, record=False))
    candidate("validation-step-3", "Validation d'une étape 3 qui n'existe pas.", "TX_STEP_UNKNOWN", tx, [first], tx.validation("david", 3, record=False, tag="-3"))
    candidate("validation-wrong-group", "david, qui n'est pas du groupe de l'étape 1, la valide.", "TX_VALIDATOR_NOT_IN_GROUP", tx, [], tx.validation("david", 1, record=False, tag="-1"))
    candidate("validation-cites-nothing", "Une validation de l'étape 2 ne cite pas celle de l'étape 1.", "TX_STEP_ORDER", tx, [first], tx.validation("eric", 2, prev=[], record=False, tag="-empty"))
    candidate("validation-step-1-cites-something", "Une validation de l'étape 1 cite une validation précédente.", "TX_STEP_ORDER", tx, [], tx.validation("clara", 1, prev=[OTHER_HASH], record=False, tag="-prev"))
    candidate("validation-other-intent", "La validation porte sur une autre transaction.", "TX_VALIDATION_WRONG_INTENT", tx, [], tx.validation("chloe", 1, intent_hash=OTHER_HASH, record=False, tag="-other"))
    candidate("validation-forged-admission", "La validation se dit de chloe mais est signée par une autre clé.", "ENV_KEY_UNKNOWN", tx, [], tx.validation("chloe", 1, signed_by="mallory", record=False, tag="-forged"))
    candidate("validation-after-expiry", "L'intention est expirée quand la validation arrive.", "TX_INTENT_EXPIRED", tx, [], first, now=IAT + LIFETIME)
    candidate("validation-is-a-send-order", "Un ordre d'envoi est présenté comme validation.", "ENV_TYPE_UNEXPECTED", tx, [first], tx.send_order())
    rejection = tx.validation("chloe", 1, decision="reject", record=False, tag="-reject")
    candidate("validation-after-reject", "clara valide l'étape 1 après le rejet de chloe : la transaction est arrêtée.", "TX_REJECTED", tx, [rejection], tx.validation("clara", 1, record=False, tag="-after"))

    tx = Tx(world, "v-creator", v1, creator="basile")
    candidate("validation-by-creator", "basile valide l'étape 1 de sa propre transaction.", "TX_CREATOR_VALIDATES", tx, [], tx.validation("basile", 1))

    tx = Tx(world, "v-repeat", v1)
    first = tx.validation("clara", 1)
    candidate("validation-by-same-person", "clara, qui a validé l'étape 1, valide l'étape 2.", "TX_PERSON_REPEATED", tx, [first], tx.validation("clara", 2))

    built = chain("user-removed")
    tx = Tx(world, "v-removed", built.hashes[1])
    first = tx.validation("chloe", 1)
    candidate("validation-by-removed-user", "emma valide selon la version 1, mais elle a été retirée dans la version courante.", "TX_CONFIG_CHANGED_USER", tx, [first], tx.validation("emma", 2), chain_name="user-removed")
    candidate("validation-after-group-change", "david valide selon la version 1, mais le groupe de l'étape 2 n'a plus les mêmes membres dans la version courante.", "TX_CONFIG_CHANGED_GROUP", tx, [first], tx.validation("david", 2, record=False), chain_name="user-removed")

    built = chain("account-deactivated")
    add("intent", "intent-on-deactivated-account", "Intention créée selon la version 1, alors que le compte est désactivé dans la version courante.", "TX_CONFIG_CHANGED_ACCOUNT", Tx(world, "i-changed", built.hashes[1]), chain_name="account-deactivated")

    # =========================================================================================
    # Annulation
    # =========================================================================================
    tx = Tx(world, "x", v1)
    add("cancellation", "cancellation-ok", "bruno annule sa transaction.", "OK", tx, candidate=tx.cancellation())
    add("cancellation", "cancellation-by-other-initiator", "basile, autre initiateur, annule la transaction de bruno.", "TX_CANCEL_NOT_CREATOR", tx, candidate=tx.cancellation("basile"))
    add("cancellation", "cancellation-by-validator", "chloe annule la transaction de bruno.", "TX_CANCEL_NOT_CREATOR", tx, candidate=tx.cancellation("chloe"))
    add("cancellation", "cancellation-other-intent", "L'annulation porte sur une autre transaction.", "TX_CANCEL_WRONG_INTENT", tx, candidate=tx.cancellation(intent_hash=OTHER_HASH))
    add("cancellation", "cancellation-forged", "L'annulation se dit de bruno mais est signée par une autre clé.", "ENV_KEY_UNKNOWN", tx, candidate=tx.cancellation(signed_by="mallory"))
    add("cancellation", "cancellation-is-a-reject", "Un rejet de chloe est présenté comme annulation.", "ENV_TYPE_UNEXPECTED", tx, candidate=tx.validation("chloe", 1, decision="reject", record=False))

    # =========================================================================================
    # Avancement
    # =========================================================================================
    def progress(name, description, tx: Tx, accepted: list, state: str, step: int, **kwargs):
        add("progress", name, description, "OK", tx, accepted=accepted, expectState={"state": state, "step": step}, **kwargs)

    tx = Tx(world, "p", v1)
    first, second, third = tx.validation("chloe", 1), tx.validation("david", 2), tx.validation("emma", 2)
    progress("progress-new", "Aucune validation : l'étape 1 est en cours.", tx, [], "AWAITING_VALIDATION", 1)
    progress("progress-step-1-done", "L'étape 1 a son quorum : l'étape 2 est en cours.", tx, [first], "AWAITING_VALIDATION", 2)
    progress("progress-step-2-half", "L'étape 2 a une validation sur deux.", tx, [first, second], "AWAITING_VALIDATION", 2)
    progress("progress-ready", "Toutes les étapes ont leur quorum.", tx, [first, second, third], "READY_TO_SEND", 2)
    progress("progress-expired", "L'intention expire avant la fin des validations.", tx, [first], "EXPIRED", 2, now=IAT + LIFETIME)
    progress("progress-ready-expired", "L'intention expire après les validations, avant l'envoi.", tx, [first, second, third], "EXPIRED", 2, now=IAT + LIFETIME)
    rejection = tx.validation("eric", 2, decision="reject", record=False)
    progress("progress-rejected", "Un rejet à l'étape 2 arrête la transaction.", tx, [first, second, rejection], "REJECTED", 2)

    return {
        "description": "Règles d'une transaction. « chains » : chaînes de configuration nommées (ancre, puis versions et approbations). Chaque cas nomme sa chaîne, donne l'instant « now » et, selon « kind », ce qu'il faut présenter aux règles. « expect » vaut OK ou le code du premier refus.",
        "chains": {name: built.document() for name, built in chains.items()},
        "cases": cases,
    }
