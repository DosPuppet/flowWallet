"""Preuve du lot 0 : la bibliothèque TypeScript, exécutée dans Chromium, donne sur les vecteurs
communs les mêmes résultats que Java et Python."""

import pytest

from conftest import case_id, load_cases


def test_browser_offers_what_the_wallet_needs(chromium):
    """Sur http://localhost : contexte sécurisé, WebCrypto et IndexedDB."""
    environment = chromium.call("environment")

    assert environment["secureContext"] is True
    assert environment["subtle"] is True
    assert environment["indexedDb"] is True
    assert "Chrome" in environment["userAgent"]


@pytest.mark.parametrize("case", load_cases("strict-json.json"), ids=lambda c: c["name"])
def test_strict_json_in_browser(chromium, case):
    result = chromium.call("strictJson", {"input": case["input"]})

    assert result["accept"] is case["accept"]
    if "expect" in case:
        assert result["value"] == case["expect"]


@pytest.mark.parametrize("case", load_cases("envelopes.json"), ids=case_id)
def test_envelope_in_browser(chromium, case):
    result = chromium.call(
        "verify",
        {"envelope": case["envelope"], "keys": case["keys"], "expectedTyp": case["expectedTyp"]},
    )

    assert result == case["expect"], case["description"]


@pytest.mark.parametrize("case", load_cases("keyfiles.json"), ids=case_id)
def test_keyfile_in_browser(chromium, case):
    result = chromium.call("openKeyFile", {"keyfile": case["keyfile"], "password": case["password"]})

    assert result["result"] == case["expect"], case["description"]
    if case["expect"] == "OK":
        assert result["pub"] == case["pub"]
