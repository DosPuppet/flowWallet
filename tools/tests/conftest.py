"""Fixtures communes : vecteurs de test, outil Java, page de preuve dans Chromium."""

import json
from pathlib import Path

import pytest

from custody import b64
from proof.chromium import ChromiumHarness
from proof.java_tool import JavaTool

ROOT = Path(__file__).resolve().parent.parent.parent
VECTORS = ROOT / "protocol" / "vectors"
SCHEMAS = ROOT / "protocol" / "schemas"


def load_cases(name: str) -> list:
    """Les cas d'un fichier de ``protocol/vectors/``."""
    return json.loads((VECTORS / name).read_text(encoding="utf-8"))["cases"]


def case_id(case: dict) -> str:
    return f"{case.get('producer', 'python')}/{case['name']}"


@pytest.fixture(scope="session")
def test_keys() -> dict:
    """Clés de test des personnages du scénario de démonstration."""
    return json.loads((VECTORS / "keys.json").read_text(encoding="utf-8"))["personas"]


@pytest.fixture(scope="session")
def java_tool() -> JavaTool:
    """Implémentation Java du protocole (compilée par Maven au premier usage)."""
    return JavaTool()


@pytest.fixture(scope="session")
def chromium(browser) -> ChromiumHarness:
    """Implémentation TypeScript du protocole, dans un vrai Chromium."""
    assert browser.browser_type.name == "chromium", "les preuves du lot 0 se font dans Chromium"
    with ChromiumHarness(browser) as harness:
        yield harness


@pytest.fixture(scope="session")
def sample_payload() -> bytes:
    """Le contenu de l'intention du scénario de démonstration."""
    for case in load_cases("envelopes.json"):
        if case["name"] == "intent-bruno":
            return b64.decode(json.loads(b64.decode(case["envelope"]))["payload"])
    raise AssertionError("vecteur intent-bruno introuvable")
