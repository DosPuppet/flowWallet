"""Les vecteurs communs, rejoués par l'implémentation Python."""

import pytest

from conftest import case_id, load_cases
from custody import b64, envelope, keyfile, strictjson
from custody.errors import ProtocolError


@pytest.mark.parametrize("case", load_cases("strict-json.json"), ids=lambda c: c["name"])
def test_strict_json(case):
    data = b64.decode(case["input"])
    if case["accept"]:
        value = strictjson.loads(data)
        if "expect" in case:
            assert value == case["expect"]
    else:
        with pytest.raises(strictjson.StrictJsonError):
            strictjson.loads(data)


@pytest.mark.parametrize("case", load_cases("envelopes.json"), ids=case_id)
def test_envelope(case):
    data = b64.decode(case["envelope"])
    try:
        opened = envelope.open_envelope(data, case["keys"], case["expectedTyp"])
        actual = "OK"
    except ProtocolError as exc:
        opened, actual = None, exc.code

    assert actual == case["expect"], case["description"]
    if opened is not None:
        assert opened.content_hash == case["contentHash"]


@pytest.mark.parametrize("case", load_cases("keyfiles.json"), ids=case_id)
def test_keyfile(case):
    data = b64.decode(case["keyfile"])
    try:
        key = keyfile.open_keyfile(data, case["password"])
        actual = "OK"
    except ProtocolError as exc:
        key, actual = None, exc.code

    assert actual == case["expect"], case["description"]
    if key is not None:
        assert envelope.public_entry(key)["pub"] == case["pub"]


def test_valid_envelopes_cover_the_three_producers():
    producers = {c["producer"] for c in load_cases("envelopes.json") if c["expect"] == "OK"}

    assert producers == {"python", "java", "chromium"}


def test_oversized_envelope_is_refused_before_parsing():
    with pytest.raises(ProtocolError) as refusal:
        envelope.parse(bytes(envelope.MAX_ENVELOPE_BYTES + 1))

    assert refusal.value.code == "ENV_TOO_LARGE"
