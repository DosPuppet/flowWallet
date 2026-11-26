"""Vecteurs de la chaîne de configuration (docs/PROTOCOL.md, section 7.1).

Chaque cas est une suite de versions avec leurs approbations, à présenter dans l'ordre à partir
de l'ancre. Le résultat attendu est ``OK`` si toute la suite est acceptée, sinon le code du
premier refus — par construction, toujours celui de la dernière version du cas.
"""

import hashlib
import json

from custody import b64, objects

from .base import T0, content_hash, fixed_id
from .world import Chain, World, approval, by_id, encoded, initial_config, rich_config

OTHER_HASH = hashlib.sha256(b"autre version").hexdigest()


def document(keys: dict) -> dict:
    world = World(keys)
    cases = []

    def add(name, description, chain: Chain, expect, anchor=None):
        cases.append({
            "name": name,
            "description": description,
            "anchor": anchor or chain.anchor,
            "steps": chain.steps,
            "expect": expect,
        })

    def base(name) -> Chain:
        return Chain(world, name)

    # --- Chaînes acceptées -------------------------------------------------------------------
    add("ok-initial", "La version initiale seule, égale à l'ancre.", base("ok-initial"), "OK")
    add("ok-two-versions", "Version 1 approuvée par deux des trois administrateurs de la version 0.", base("ok-two").add_rich(), "OK")
    add("ok-all-admins-approve", "Plus d'approbations que le quorum : accepté.", base("ok-all").add_rich(approvers=("alice", "albert", "anna")), "OK")
    add("ok-author-does-not-approve", "L'auteur ne signe pas d'approbation ; deux autres administrateurs approuvent.", base("ok-author").add_rich(approvers=("albert", "anna")), "OK")
    add("ok-three-versions", "Version 2 écrite par albert, approuvée par albert et anna.", base("ok-three").add_rich().add_rich(approvers=("albert", "anna"), signer="albert"), "OK")

    def new_admins(content):
        # zoe remplace anna ; le quorum passe à trois.
        content["admins"] = [world.person(admin) for admin in ("alice", "albert", "zoe")]
        content["adminQuorum"] = 3

    add("ok-admins-replaced", "La version 1 change les administrateurs ; la version 2 est approuvée par ceux de la version 1.",
        base("ok-admins").add_rich(new_admins).add_rich(new_admins, approvers=("alice", "albert", "zoe"), signer="zoe"), "OK")

    def overlapping(content):
        # Affectation possible seulement en déplaçant le créateur : A = {bruno, basile}, B = {bruno}, envoi = {basile, fanny}.
        by_id(content["groups"], "grp-a")["members"] = ["bruno", "basile"]
        by_id(content["groups"], "grp-b")["members"] = ["bruno"]
        by_id(content["groups"], "grp-send")["members"] = ["basile", "fanny"]
        for workflow in content["workflows"]:
            workflow["steps"] = [{"group": "grp-b", "quorum": 1}]

    add("ok-workflow-overlapping-groups", "Groupes qui se recouvrent, mais une affectation de personnes distinctes existe (basile crée, bruno valide, fanny envoie).",
        base("ok-overlap").add_rich(overlapping), "OK")

    # --- Version initiale refusée -------------------------------------------------------------
    add("anchor-mismatch", "L'empreinte de la version initiale n'est pas l'ancre.", base("anchor"), "CFG_ANCHOR_MISMATCH", anchor=OTHER_HASH)
    forged = initial_config(world, "anchor-forged", admins=[world.person("mallory")], adminQuorum=1, signer="mallory")
    add("anchor-forged-initial", "Une autre version initiale, bien formée et signée par son auteur, mais qui n'est pas celle de l'ancre.",
        Chain(world, "anchor-forged", forged), "CFG_ANCHOR_MISMATCH", anchor=content_hash(world.sign(initial_config(world, "anchor"))))
    add("initial-seq-one", "La version donnée pour initiale porte le numéro 1.", Chain(world, "initial-seq", initial_config(world, "initial-seq", seq=1)), "CFG_INITIAL_FORM")
    add("initial-with-prev", "La version initiale cite une version précédente.", Chain(world, "initial-prev", initial_config(world, "initial-prev", prev=OTHER_HASH)), "CFG_INITIAL_FORM")
    add("initial-author-not-admin", "La version initiale est signée par quelqu'un qu'elle ne déclare pas administrateur.",
        Chain(world, "initial-author", initial_config(world, "initial-author", signer="mallory")), "CFG_AUTHOR_NOT_ADMIN")
    add("initial-wrong-key", "La version initiale se dit d'alice mais est signée par une autre clé.",
        Chain(world, "initial-key", initial_envelope=world.sign(initial_config(world, "initial-key"), "mallory")), "ENV_KEY_UNKNOWN")
    full = rich_config(world, "initial-full", prev=None, seq=0)
    add("initial-not-empty", "La version initiale contient déjà comptes et workflows.", Chain(world, "initial-full", full), "CFG_INITIAL_NOT_EMPTY")
    add("initial-quorum-too-high", "La version initiale exige quatre approbations pour trois administrateurs.",
        Chain(world, "initial-quorum", initial_config(world, "initial-quorum", adminQuorum=4)), "CFG_ADMIN_QUORUM")
    not_config = world.sign(objects.config_approval("alice", T0, config_hash=OTHER_HASH, seq=1, ident=fixed_id("initial-type")))
    add("initial-wrong-type", "Une approbation est présentée comme version initiale.", Chain(world, "initial-type", initial_envelope=not_config), "ENV_TYPE_UNEXPECTED")

    # --- Chaînage refusé ----------------------------------------------------------------------
    chain = base("seq")
    add("seq-skipped", "La version qui suit la 0 porte le numéro 2.", chain.add(rich_config(world, "seq", chain.head, seq=2)), "CFG_SEQ")
    chain = base("seq-same")
    add("seq-repeated", "La version qui suit la 0 porte encore le numéro 0.", chain.add(rich_config(world, "seq-same", chain.head, seq=0)), "CFG_SEQ")
    chain = base("prev")
    add("prev-mismatch", "La version 1 cite une autre version que la courante.", chain.add(rich_config(world, "prev", OTHER_HASH)), "CFG_PREV_MISMATCH")
    chain = base("prev-null")
    add("prev-null", "La version 1 ne cite aucune version.", chain.add(rich_config(world, "prev-null", None)), "CFG_PREV_MISMATCH")
    chain = base("fork").add_rich()
    add("prev-fork", "La version 2 cite la version 0 : une branche parallèle.", chain.add(rich_config(world, "fork", chain.hashes[0], seq=2)), "CFG_PREV_MISMATCH")

    # --- Auteur refusé ------------------------------------------------------------------------
    chain = base("author-user")
    add("author-is-user", "La version 1 est écrite par bruno, simple utilisateur.", chain.add(rich_config(world, "author-user", chain.head, signer="bruno")), "CFG_AUTHOR_NOT_ADMIN")
    chain = base("author-new")
    content = rich_config(world, "author-new", chain.head, signer="zoe")
    content["admins"].append(world.person("zoe"))
    add("author-admin-of-new-version-only", "La version 1 est écrite par zoe, administratrice de la version 1 seulement.", chain.add(content), "CFG_AUTHOR_NOT_ADMIN")
    chain = base("author-key")
    content = rich_config(world, "author-key", chain.head)
    add("author-wrong-key", "La version 1 se dit d'alice mais est signée par une autre clé.", chain.add(content, signed_by="mallory"), "ENV_KEY_UNKNOWN")
    chain = base("author-tampered")
    content = rich_config(world, "author-tampered", chain.head)
    signed = world.sign(content)
    content["adminQuorum"] = 1
    tampered = json.loads(signed)
    tampered["payload"] = b64.encode(objects.encode(content))
    tampered_bytes = json.dumps(tampered).encode()
    add("author-content-modified", "Le quorum est abaissé après la signature de l'auteur.",
        chain.add(content, envelope_bytes=tampered_bytes), "ENV_SIG_INVALID")

    # --- Approbations refusées ----------------------------------------------------------------
    def with_approvals(name, make):
        """Version 1 valable, avec les approbations que rend ``make(empreinte)``."""
        chain = base(name)
        content = rich_config(world, name, chain.head)
        digest = content_hash(world.sign(content))
        # La signature diffère d'un appel à l'autre, pas le contenu : l'empreinte est la bonne.
        return chain.add(content, approvals=make(digest))

    def ok(name, admin, digest, seq=1, signed_by=None):
        return approval(world, name, admin, digest, seq, signed_by)

    add("quorum-no-approval", "Aucune approbation.", with_approvals("q0", lambda h: []), "CFG_QUORUM_NOT_MET")
    add("quorum-one-approval", "Une seule approbation pour un quorum de deux.", with_approvals("q1", lambda h: [ok("q1", "alice", h)]), "CFG_QUORUM_NOT_MET")
    add("approval-duplicate", "Le même administrateur approuve deux fois.", with_approvals("dup", lambda h: [ok("dup", "alice", h), ok("dup-bis", "alice", h)]), "CFG_APPROVAL_DUPLICATE")
    add("approval-by-user", "Une approbation vient d'un utilisateur.", with_approvals("user", lambda h: [ok("user", "alice", h), ok("user", "bruno", h)]), "CFG_APPROVAL_NOT_ADMIN")
    add("approval-other-config", "Une approbation porte sur une autre version.", with_approvals("other", lambda h: [ok("other", "alice", h), ok("other", "albert", OTHER_HASH)]), "CFG_APPROVAL_WRONG_CONFIG")
    add("approval-other-seq", "Une approbation cite un autre numéro d'ordre.", with_approvals("oseq", lambda h: [ok("oseq", "alice", h), ok("oseq", "albert", h, seq=2)]), "CFG_APPROVAL_WRONG_SEQ")
    add("approval-wrong-key", "Une approbation se dit d'albert mais est signée par une autre clé.", with_approvals("akey", lambda h: [ok("akey", "alice", h), ok("akey", "albert", h, signed_by="mallory")]), "ENV_KEY_UNKNOWN")
    login = world.sign(objects.login("albert", T0, aud="http://localhost:8081", challenge="AAAA", exp=T0 + 60, ident=fixed_id("atype")))
    add("approval-wrong-type", "Une réponse de connexion d'albert est présentée comme approbation.", with_approvals("atype", lambda h: [ok("atype", "alice", h), login]), "ENV_TYPE_UNEXPECTED")

    chain = base("new-admin")
    content = rich_config(world, "new-admin", chain.head)
    content["admins"].append(world.person("zoe"))
    digest = content_hash(world.sign(content))
    add("approval-by-admin-of-new-version", "Une approbation vient de zoe, administratrice de la version approuvée et non de la précédente.",
        chain.add(content, approvals=[ok("new-admin", "alice", digest), ok("new-admin", "zoe", digest)]), "CFG_APPROVAL_NOT_ADMIN")

    add("approval-by-former-admins", "Après remplacement d'anna par zoe, anna approuve encore la version 2.",
        base("former").add_rich(new_admins).add_rich(new_admins, approvers=("alice", "albert", "anna")), "CFG_APPROVAL_NOT_ADMIN")
    add("quorum-of-previous-version", "La version 1 porte le quorum à trois ; la version 2 n'a que deux approbations.",
        base("raised").add_rich(new_admins).add_rich(new_admins, approvers=("alice", "albert")), "CFG_QUORUM_NOT_MET")

    # --- Règles de publication ----------------------------------------------------------------
    def rule(name, description, expect, mutate):
        add(name, description, base(name).add_rich(mutate), expect)

    rule("duplicate-user", "Deux utilisateurs ont le même identifiant.", "CFG_DUPLICATE_ID",
         lambda c: c["users"].append(world.person("mallory", id="bruno")))
    rule("duplicate-admin-and-user", "Une même personne est administratrice et utilisatrice.", "CFG_DUPLICATE_ID",
         lambda c: c["users"].append(world.person("mallory", id="alice")))
    rule("duplicate-group", "Deux groupes ont le même identifiant.", "CFG_DUPLICATE_ID",
         lambda c: c["groups"].append({"id": "grp-a", "name": "Doublon", "members": []}))
    rule("duplicate-account-id", "Deux comptes ont le même identifiant.", "CFG_DUPLICATE_ID",
         lambda c: c["accounts"].append(dict(by_id(c["accounts"], "acc-idle"), address="0x" + "11" * 20, keyRef="hsm-key-9")))
    rule("duplicate-workflow-id", "Deux workflows ont le même identifiant.", "CFG_DUPLICATE_ID",
         lambda c: c["workflows"].append(dict(by_id(c["workflows"], "wf-main"), account="acc-idle")))
    rule("duplicate-network", "Deux réseaux ont le même identifiant.", "CFG_DUPLICATE_ID",
         lambda c: c["networks"].append(dict(c["networks"][0])))

    rule("key-off-curve", "Une clé inscrite n'est pas un point de la courbe.", "CFG_KEY_INVALID",
         lambda c: by_id(c["users"], "felix").update(keys=[{"alg": "ES256", "pub": b64.encode(b"\x04" + b"\x01" * 64)}]))
    rule("key-repeated", "La même clé figure deux fois chez une personne.", "CFG_KEY_REPEATED",
         lambda c: by_id(c["users"], "felix").update(keys=[world.pub("felix"), world.pub("felix")]))
    rule("key-shared-users", "Deux utilisateurs ont la même clé.", "CFG_KEY_SHARED",
         lambda c: by_id(c["users"], "felix").update(keys=[world.pub("fanny")]))
    rule("key-shared-admin-user", "Un administrateur et un utilisateur ont la même clé.", "CFG_KEY_SHARED",
         lambda c: by_id(c["users"], "felix").update(keys=[world.pub("alice")]))
    rule("key-shared-second-key", "La seconde clé d'un utilisateur est celle d'un autre.", "CFG_KEY_SHARED",
         lambda c: by_id(c["users"], "felix").update(keys=[world.pub("felix"), world.pub("fanny")]))

    rule("admin-quorum-too-high", "Le quorum des administrateurs dépasse leur nombre.", "CFG_ADMIN_QUORUM",
         lambda c: c.update(adminQuorum=4))
    rule("admin-in-group", "Un administrateur figure dans un groupe de workflow.", "CFG_ADMIN_IN_GROUP",
         lambda c: by_id(c["groups"], "grp-send")["members"].append("alice"))
    rule("unknown-member", "Un groupe cite une personne qui n'existe pas.", "CFG_UNKNOWN_REFERENCE",
         lambda c: by_id(c["groups"], "grp-send")["members"].append("gaston"))
    rule("unknown-account-network", "Un compte cite un réseau qui n'existe pas.", "CFG_UNKNOWN_REFERENCE",
         lambda c: by_id(c["accounts"], "acc-idle").update(network="mainnet"))
    rule("unknown-workflow-account", "Un workflow cite un compte qui n'existe pas.", "CFG_UNKNOWN_REFERENCE",
         lambda c: by_id(c["workflows"], "wf-frozen").update(account="acc-ghost"))
    rule("unknown-workflow-step-group", "Une étape cite un groupe qui n'existe pas.", "CFG_UNKNOWN_REFERENCE",
         lambda c: by_id(c["workflows"], "wf-main")["steps"][1].update(group="grp-ghost"))
    rule("unknown-workflow-sender-group", "Le groupe d'envoi n'existe pas.", "CFG_UNKNOWN_REFERENCE",
         lambda c: by_id(c["workflows"], "wf-main").update(senderGroup="grp-ghost"))
    rule("fee-caps", "Le plafond du pourboire dépasse le plafond du prix du gaz.", "CFG_FEE_CAPS",
         lambda c: c["networks"][0].update(maxPriorityFeePerGasWei="100000000001"))
    rule("account-same-address", "Deux comptes ont la même adresse sur le même réseau.", "CFG_ACCOUNT_DUPLICATE",
         lambda c: by_id(c["accounts"], "acc-idle").update(address=by_id(c["accounts"], "acc-main")["address"]))
    rule("account-same-key", "Deux comptes ont la même clé du HSM.", "CFG_ACCOUNT_DUPLICATE",
         lambda c: by_id(c["accounts"], "acc-idle").update(keyRef="hsm-key-1"))
    rule("workflow-duplicate", "Deux workflows pour le même compte et le même type d'intention.", "CFG_WORKFLOW_DUPLICATE",
         lambda c: c["workflows"].append(dict(by_id(c["workflows"], "wf-main"), id="wf-bis")))

    rule("unsatisfiable-quorum", "Une étape exige cinq validations d'un groupe de quatre.", "CFG_WORKFLOW_UNSATISFIABLE",
         lambda c: by_id(c["workflows"], "wf-main")["steps"][1].update(quorum=5))
    rule("unsatisfiable-empty-sender-group", "Le groupe d'envoi est vide.", "CFG_WORKFLOW_UNSATISFIABLE",
         lambda c: by_id(c["groups"], "grp-send").update(members=[]))

    def creator_alone(content):
        by_id(content["groups"], "grp-a")["members"] = ["bruno"]
        by_id(content["groups"], "grp-b")["members"] = ["bruno"]

    rule("unsatisfiable-creator-must-validate", "Le seul initiateur est aussi le seul valideur de l'étape 1.", "CFG_WORKFLOW_UNSATISFIABLE", creator_alone)

    def nobody_left(content):
        # bruno crée, basile valide — ou l'inverse — et il ne reste personne pour envoyer.
        by_id(content["groups"], "grp-a")["members"] = ["bruno"]
        by_id(content["groups"], "grp-b")["members"] = ["bruno", "basile"]
        by_id(content["groups"], "grp-send")["members"] = ["basile"]
        for workflow in content["workflows"]:
            workflow["steps"] = [{"group": "grp-b", "quorum": 1}]

    rule("unsatisfiable-nobody-left-to-send", "Chaque groupe a assez de membres, mais pas pour des personnes toutes distinctes.", "CFG_WORKFLOW_UNSATISFIABLE", nobody_left)

    return {
        "description": "Chaînes de configuration : présenter « steps » dans l'ordre à partir de « anchor » (la première version n'a pas d'approbation). « expect » vaut OK ou le code du premier refus.",
        "cases": cases,
    }
