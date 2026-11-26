"""Lecture JSON stricte (docs/PROTOCOL.md, section « JSON strict »).

Cette implémentation s'appuie sur le module ``json`` de Python, durci par des crochets ; celles
de Java et de TypeScript sont des analyseurs écrits à la main. Les trois doivent accepter et
refuser exactement les mêmes entrées : ``protocol/vectors/strict-json.json`` le vérifie.
"""

import json
import re

MAX_DEPTH = 32
MAX_SAFE_INTEGER = 2**53 - 1

_INT = re.compile(r"-?(0|[1-9][0-9]*)\Z")


class StrictJsonError(ValueError):
    """L'entrée n'est pas du JSON strict."""


def _reject_duplicates(pairs):
    obj = {}
    for key, value in pairs:
        if key in obj:
            raise StrictJsonError(f"clé en double : {key!r}")
        obj[key] = value
    return obj


def _parse_int(text: str) -> int:
    # « -0 » est refusé : un entier n'a qu'une écriture.
    if not _INT.match(text) or text == "-0":
        raise StrictJsonError(f"entier mal écrit : {text}")
    value = int(text)
    if abs(value) > MAX_SAFE_INTEGER:
        raise StrictJsonError("entier hors de l'intervalle sûr")
    return value


def _reject(text: str):
    raise StrictJsonError(f"nombre non entier refusé : {text}")


def _check(value, depth: int) -> None:
    """Profondeur maximale et absence de demi-codet isolé dans les chaînes."""
    if isinstance(value, str):
        try:
            value.encode("utf-8")
        except UnicodeEncodeError as exc:
            raise StrictJsonError("demi-codet isolé dans une chaîne") from exc
    elif isinstance(value, (dict, list)):
        if depth >= MAX_DEPTH:
            raise StrictJsonError("imbrication trop profonde")
        if isinstance(value, dict):
            for key, item in value.items():
                _check(key, depth + 1)
                _check(item, depth + 1)
        else:
            for item in value:
                _check(item, depth + 1)


def loads(data: bytes):
    """Lit des octets JSON stricts ; lève :class:`StrictJsonError` sinon.

    Rend des ``dict``, ``list``, ``str``, ``int``, ``bool`` et ``None``.
    """
    if not isinstance(data, (bytes, bytearray)):
        raise TypeError("loads attend des octets")
    try:
        text = bytes(data).decode("utf-8")
    except UnicodeDecodeError as exc:
        raise StrictJsonError("UTF-8 invalide") from exc
    try:
        value = json.loads(
            text,
            object_pairs_hook=_reject_duplicates,
            parse_int=_parse_int,
            parse_float=_reject,
            parse_constant=_reject,
        )
    except StrictJsonError:
        raise
    except (ValueError, RecursionError) as exc:
        raise StrictJsonError(str(exc)) from exc
    _check(value, 0)
    return value
