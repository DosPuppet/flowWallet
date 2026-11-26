"""Appelle l'implémentation Java du protocole depuis Python.

L'outil Java (``ProofTool``, dans les sources de test de ``backend/custody-protocol``) est compilé
par Maven au premier appel, puis lancé directement avec ``java`` : le module n'a aucune dépendance
en dehors du JDK.
"""

import json
import os
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
MODULE = ROOT / "backend" / "custody-protocol"
MAIN_CLASS = "io.flowwallet.custody.protocol.ProofTool"


class JavaTool:
    """Vérifie et signe des enveloppes avec le JDK."""

    def __init__(self):
        mvnw = "mvnw.cmd" if os.name == "nt" else "./mvnw"
        subprocess.run(
            [mvnw, "-B", "-ntp", "-q", "-pl", "custody-protocol", "test-compile"],
            cwd=ROOT / "backend",
            check=True,
        )
        self._classpath = os.pathsep.join(
            str(MODULE / "target" / name) for name in ("classes", "test-classes")
        )

    def _run(self, *args: str) -> str:
        done = subprocess.run(
            ["java", "-cp", self._classpath, MAIN_CLASS, *args],
            check=True,
            capture_output=True,
            text=True,
        )
        return done.stdout.strip()

    def verify(self, envelope: bytes, keys: list, expected_typ: str | None = None) -> str:
        """Rend ``OK`` ou le code de refus."""
        with tempfile.TemporaryDirectory() as tmp:
            envelope_path, keys_path = Path(tmp, "envelope.json"), Path(tmp, "keys.json")
            envelope_path.write_bytes(envelope)
            keys_path.write_text(json.dumps({"keys": keys}), encoding="utf-8")
            extra = [expected_typ] if expected_typ else []
            return self._run("verify", str(envelope_path), str(keys_path), *extra)

    def sign(self, payload: bytes, pkcs8_b64: str, pub_b64: str) -> bytes:
        """Signe les octets d'un contenu avec une clé de test ; rend le texte de l'enveloppe."""
        with tempfile.TemporaryDirectory() as tmp:
            payload_path, out_path = Path(tmp, "payload.json"), Path(tmp, "envelope.json")
            payload_path.write_bytes(payload)
            self._run("sign", str(payload_path), pkcs8_b64, pub_b64, str(out_path))
            return out_path.read_bytes()
