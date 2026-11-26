"""Base64url strict (RFC 4648 §5) : sans remplissage, forme canonique seulement."""

import base64
import re

_ALPHABET = re.compile(r"[A-Za-z0-9_-]*\Z")


def encode(data: bytes) -> str:
    """Encode sans caractère de remplissage « = »."""
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def decode(text: str) -> bytes:
    """Décode ; lève ``ValueError`` si le texte n'est pas la forme canonique.

    Sont refusés : un caractère hors alphabet, le remplissage « = », une longueur impossible
    et des bits de fin non nuls (deux textes différents ne doivent pas donner les mêmes octets).
    """
    if not isinstance(text, str) or not _ALPHABET.match(text) or len(text) % 4 == 1:
        raise ValueError("base64url invalide")
    data = base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))
    if encode(data) != text:
        raise ValueError("base64url non canonique")
    return data
