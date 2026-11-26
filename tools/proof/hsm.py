"""Lance le HSM simulé comme un vrai processus, pour l'éprouver de l'extérieur.

Le service est construit par Maven au premier usage, puis lancé avec ``java -jar`` sur un port
libre, avec un dossier de données et des secrets propres au test.
"""

import os
import socket
import subprocess
import time
from pathlib import Path

import requests

ROOT = Path(__file__).resolve().parent.parent.parent
BACKEND = ROOT / "backend"
JAR = BACKEND / "hsm-simulator" / "target" / "hsm-simulator-0.1.0-SNAPSHOT.jar"

# Secrets de test : publics, ils ne protègent rien.
ACCESS_TOKEN = "jeton-des-tests-python-0123456789abcdef"
MASTER_KEY = "a0" * 32


def build() -> None:
    """Construit le jar du HSM simulé (sans rejouer les tests Java)."""
    mvnw = "mvnw.cmd" if os.name == "nt" else "./mvnw"
    subprocess.run(
        [mvnw, "-B", "-ntp", "-q", "-pl", "hsm-simulator", "-am", "package", "-DskipTests"],
        cwd=BACKEND,
        check=True,
    )


def free_port() -> int:
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        return probe.getsockname()[1]


class HsmProcess:
    """Un HSM simulé en cours d'exécution."""

    def __init__(self, data_dir: Path, *, access_token: str | None = ACCESS_TOKEN, master_key: str | None = MASTER_KEY):
        self.data_dir = data_dir
        self.port = free_port()
        self.url = f"http://127.0.0.1:{self.port}"
        self.token = access_token
        env = {k: v for k, v in os.environ.items() if not k.startswith("HSM_")}
        env["HSM_DATA_DIR"] = str(data_dir)
        if access_token is not None:
            env["HSM_ACCESS_TOKEN"] = access_token
        if master_key is not None:
            env["HSM_MASTER_KEY"] = master_key
        self.log = data_dir.parent / f"hsm-{self.port}.log"
        self._output = self.log.open("w", encoding="utf-8")
        self.process = subprocess.Popen(
            ["java", "-jar", str(JAR), f"--server.port={self.port}"],
            env=env,
            stdout=self._output,
            stderr=subprocess.STDOUT,
        )

    def wait_until_ready(self, timeout: float = 30.0) -> "HsmProcess":
        """Attend que le point d'état réponde ; échoue si le processus s'arrête avant."""
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if self.process.poll() is not None:
                raise RuntimeError(f"le HSM simulé s'est arrêté au démarrage :\n{self.output()[-2000:]}")
            try:
                if requests.get(f"{self.url}/hsm/v1/status", timeout=1).status_code == 200:
                    return self
            except requests.ConnectionError:
                pass
            time.sleep(0.1)
        self.stop()
        raise RuntimeError("le HSM simulé n'a pas démarré à temps")

    def wait_for_exit(self, timeout: float = 30.0) -> int:
        """Attend la fin du processus et rend son code de sortie."""
        try:
            return self.process.wait(timeout)
        finally:
            self.stop()

    def output(self) -> str:
        if not self._output.closed:
            self._output.flush()
        return self.log.read_text(encoding="utf-8", errors="replace")

    def stop(self) -> None:
        if self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(10)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait(5)
        if not self._output.closed:
            self._output.close()

    # --- Appels -------------------------------------------------------------------------------

    def call(self, method: str, path: str, body: dict | None = None, token: str | None = "default"):
        """Appel HTTP ; ``token=None`` : sans en-tête d'autorisation."""
        headers = {}
        if token == "default":
            token = self.token
        if token is not None:
            headers["Authorization"] = f"Bearer {token}"
        return requests.request(method, self.url + path, json=body, headers=headers, timeout=10)

    def create_key(self) -> str:
        response = self.call("POST", "/hsm/v1/keys")
        assert response.status_code == 201, response.text
        return response.json()["keyRef"]

    def public_key(self, key_ref: str) -> bytes:
        response = self.call("GET", f"/hsm/v1/keys/{key_ref}/public")
        assert response.status_code == 200, response.text
        return bytes.fromhex(response.json()["publicKey"])

    def sign(self, key_ref: str, digest: bytes) -> bytes:
        response = self.call("POST", f"/hsm/v1/keys/{key_ref}/sign", {"digest": digest.hex()})
        assert response.status_code == 200, response.text
        return bytes.fromhex(response.json()["signature"])
