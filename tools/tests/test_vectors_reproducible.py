"""Les fichiers de ``protocol/vectors/`` sont bien ceux que produit le code de ``tools/vectorgen``.

Les producteurs Python sont déterministes (signatures RFC 6979, identifiants et dates fixes) :
un fichier qui diffère de ce qu'ils produisent a été modifié à la main, ou n'a pas été régénéré
après un changement des producteurs.
"""

import json

import pytest

from conftest import VECTORS
from vectorgen import config_chains, object_forms, transactions
from vectorgen.eip1559 import eip1559_cases
from vectorgen.envelopes import Cases, demo_scenario, refusal_cases
from vectorgen.keyfiles import keyfile_cases
from vectorgen.strict_json import strict_json_cases

HINT = "régénérer avec : python tools/gen_vectors.py"


@pytest.fixture(scope="module")
def keys() -> dict:
    return json.loads((VECTORS / "keys.json").read_text(encoding="utf-8"))


def on_disk(name: str) -> dict:
    return json.loads((VECTORS / name).read_text(encoding="utf-8"))


def from_python(cases: list) -> list:
    return [case for case in cases if case.get("producer", "python") == "python"]


@pytest.mark.parametrize(
    "name, produce",
    [
        ("objects.json", object_forms.document),
        ("config-chains.json", config_chains.document),
        ("transactions.json", transactions.document),
    ],
)
def test_rule_vectors_are_up_to_date(name, produce, keys):
    assert on_disk(name) == produce(keys), HINT


def test_envelope_vectors_are_up_to_date(keys):
    cases = Cases()
    refusal_cases(keys, cases, demo_scenario(keys, cases))

    assert from_python(on_disk("envelopes.json")["cases"]) == cases.items, HINT


def test_keyfile_vectors_are_up_to_date(keys):
    assert from_python(on_disk("keyfiles.json")["cases"]) == keyfile_cases(keys), HINT


def test_strict_json_vectors_are_up_to_date():
    assert on_disk("strict-json.json")["cases"] == strict_json_cases(), HINT


def test_eip1559_vectors_are_up_to_date():
    assert on_disk("eip1559.json") == eip1559_cases(), HINT
