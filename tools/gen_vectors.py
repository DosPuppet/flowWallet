"""Produit les vecteurs de test de ``protocol/vectors/``.

Usage (depuis la racine du dépôt, après ``source ./env.sh``) ::

    python tools/gen_vectors.py              # vecteurs produits par Python
    python tools/gen_vectors.py --java       # ajoute ou remplace ceux produits par Java
    python tools/gen_vectors.py --chromium   # ajoute ou remplace ceux produits dans Chromium

Les clés de test de ``keys.json`` sont créées une fois puis conservées. Les signatures ECDSA
sont aléatoires : régénérer change les signatures, pas les contenus. Les vecteurs produits par
un langage que l'on ne régénère pas sont repris du fichier existant.

Ces clés sont publiques et ne protègent rien : elles ne servent qu'aux tests.

Les producteurs sont dans ``tools/vectorgen/`` : un module par fichier de vecteurs.
"""

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from custody import b64, envelope, keyfile, objects  # noqa: E402
from vectorgen import config_chains, object_forms, transactions  # noqa: E402
from vectorgen.base import VECTORS, load_or_create_keys, previous_cases, pub, write  # noqa: E402
from vectorgen.eip1559 import eip1559_cases  # noqa: E402
from vectorgen.envelopes import Cases, demo_scenario, refusal_cases  # noqa: E402
from vectorgen.keyfiles import keyfile_cases  # noqa: E402
from vectorgen.strict_json import strict_json_cases  # noqa: E402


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

    # Lot 0 : enveloppe, JSON strict, fichier de clé, couche Ethereum (trois langages)
    write("strict-json.json", {"description": "Lecture JSON stricte : « input » est le texte en base64url ; « expect », s'il est présent, est la valeur attendue.", "cases": strict_json_cases()})
    write("envelopes.json", {"description": "Enveloppes signées : « envelope » est le texte de l'enveloppe en base64url ; « keys » sont les clés inscrites pour le signataire ; « expect » vaut OK ou le code de refus.", "cases": envelope_cases})
    write("eip1559.json", eip1559_cases())
    write("keyfiles.json", {"description": "Fichiers de clé : « keyfile » est le texte du fichier en base64url ; « expect » vaut OK ou le code de refus.", "cases": key_cases})

    # Lot 1 : forme des objets et règles (codées en Java ; vecteurs construits ici)
    write("objects.json", object_forms.document(keys))
    write("config-chains.json", config_chains.document(keys))
    write("transactions.json", transactions.document(keys))


if __name__ == "__main__":
    main()
