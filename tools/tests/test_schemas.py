"""Les schémas JSON de ``protocol/schemas/`` décrivent bien les objets des vecteurs."""

import copy
import json

import pytest
from jsonschema import Draft202012Validator
from referencing import Registry, Resource

from conftest import SCHEMAS, case_id, load_cases
from custody import b64

PREFIX = "urn:flowwallet:schema:"


def _load() -> dict:
    schemas = {}
    for path in sorted(SCHEMAS.glob("*.schema.json")):
        schema = json.loads(path.read_text(encoding="utf-8"))
        Draft202012Validator.check_schema(schema)
        assert schema["$id"] == PREFIX + path.name.removesuffix(".schema.json")
        schemas[schema["$id"]] = schema
    return schemas


SCHEMA_DOCUMENTS = _load()
REGISTRY = Registry().with_resources(
    (uri, Resource.from_contents(schema)) for uri, schema in SCHEMA_DOCUMENTS.items()
)


def errors(name: str, instance) -> list:
    validator = Draft202012Validator(SCHEMA_DOCUMENTS[PREFIX + name], registry=REGISTRY)
    return [error.message for error in validator.iter_errors(instance)]


VALID_ENVELOPES = [c for c in load_cases("envelopes.json") if c["expect"] == "OK"]
VALID_KEYFILES = [c for c in load_cases("keyfiles.json") if c["expect"] == "OK"]


def payload_of(case: dict) -> dict:
    return json.loads(b64.decode(json.loads(b64.decode(case["envelope"]))["payload"]))


@pytest.mark.parametrize("case", VALID_ENVELOPES, ids=case_id)
def test_valid_envelope_matches_its_schemas(case):
    document = json.loads(b64.decode(case["envelope"]))
    payload = payload_of(case)

    assert errors("envelope", document) == []
    for entry in document["signatures"]:
        assert errors("protected-header", json.loads(b64.decode(entry["protected"]))) == []
    assert errors(payload["typ"].removeprefix("custody."), payload) == []


def test_every_object_type_has_a_valid_vector():
    described = {name.removeprefix(PREFIX) for name in SCHEMA_DOCUMENTS} - {
        "common", "envelope", "protected-header", "keyfile",
    }
    exercised = {payload_of(case)["typ"].removeprefix("custody.") for case in VALID_ENVELOPES}

    assert exercised == described


@pytest.mark.parametrize("case", VALID_KEYFILES, ids=case_id)
def test_valid_keyfile_matches_its_schema(case):
    assert errors("keyfile", json.loads(b64.decode(case["keyfile"]))) == []


def intent() -> dict:
    return copy.deepcopy(next(payload_of(c) for c in VALID_ENVELOPES if c["name"] == "intent-bruno"))


@pytest.mark.parametrize(
    "change",
    [
        lambda c: c.update(memo="champ inconnu"),
        lambda c: c["params"].update(data="0x"),
        lambda c: c["params"].update(amountWei=250000000000000000),
        lambda c: c["params"].update(amountWei="0"),
        lambda c: c["params"].update(amountWei="0.25"),
        lambda c: c["params"].update(to="0x70997970C51812dc3A010C7d01b50e0d17dc79C8"),
        lambda c: c.update(kind="erc20.transfer"),
        lambda c: c.update(config="abc"),
        lambda c: c.pop("exp"),
        lambda c: c.update(v=2),
    ],
    ids=[
        "unknown-field", "unknown-param", "amount-as-number", "zero-amount", "decimal-amount",
        "checksum-address", "unknown-kind", "short-hash", "missing-exp", "version-2",
    ],
)
def test_schema_refuses_a_malformed_intent(change):
    content = intent()
    change(content)

    assert errors("intent", content) != []


OBJECT_CASES = [c for c in load_cases("objects.json") if c["schema"] is not None]


@pytest.mark.parametrize("case", OBJECT_CASES, ids=lambda c: c["name"])
def test_schema_agrees_with_the_object_reader(case):
    """Le schéma JSON et le lecteur d'objets Java disent la même chose du même contenu.

    Seule différence admise, portée par le vecteur lui-même : le tri des listes d'empreintes,
    qu'un schéma JSON ne sait pas exprimer.
    """
    payload = payload_of(case)

    accepted_by_schema = errors(payload["typ"].removeprefix("custody."), payload) == []

    assert accepted_by_schema is case["schema"], case["description"]
    if case["expect"] == "OK":
        assert accepted_by_schema
