"""Codes d'erreur du protocole (docs/PROTOCOL.md, section « Codes de refus »).

Les trois implémentations (Java, TypeScript, Python) rendent le même code pour le même
vecteur : c'est ce que vérifient les tests sur ``protocol/vectors/``.
"""


class ProtocolError(Exception):
    """Refus d'un objet du protocole, avec son code."""

    def __init__(self, code: str, detail: str = ""):
        super().__init__(f"{code}: {detail}" if detail else code)
        self.code = code
        self.detail = detail


# JSON strict
JSON_INVALID = "JSON_INVALID"

# Enveloppe
ENV_TOO_LARGE = "ENV_TOO_LARGE"
ENV_MALFORMED = "ENV_MALFORMED"
ENV_BASE64 = "ENV_BASE64"
ENV_PAYLOAD_JSON = "ENV_PAYLOAD_JSON"
ENV_PAYLOAD_FIELDS = "ENV_PAYLOAD_FIELDS"
ENV_HEADER = "ENV_HEADER"
ENV_ALG = "ENV_ALG"
ENV_TYPE_MISMATCH = "ENV_TYPE_MISMATCH"
ENV_SIG_DUPLICATE = "ENV_SIG_DUPLICATE"
ENV_TYPE_UNEXPECTED = "ENV_TYPE_UNEXPECTED"
ENV_KEY_INVALID = "ENV_KEY_INVALID"
ENV_KEY_UNKNOWN = "ENV_KEY_UNKNOWN"
ENV_ALG_MISMATCH = "ENV_ALG_MISMATCH"
ENV_KEY_MISSING = "ENV_KEY_MISSING"
ENV_SIG_INVALID = "ENV_SIG_INVALID"

# Fichier de clé
KEYFILE_MALFORMED = "KEYFILE_MALFORMED"
KEYFILE_UNSUPPORTED = "KEYFILE_UNSUPPORTED"
KEYFILE_WEAK_KDF = "KEYFILE_WEAK_KDF"
KEYFILE_DECRYPT = "KEYFILE_DECRYPT"
KEYFILE_KEY_MISMATCH = "KEYFILE_KEY_MISMATCH"
