"""Lance les services du prototype comme de vrais processus, pour les éprouver de l'extérieur.

Chaque service tourne sur un port libre, avec son dossier de données et ses secrets de test.
Les processus sont arrêtés par leur numéro, jamais par un motif de nom.
"""

import json
import os
import signal
import socket
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import requests

ROOT = Path(__file__).resolve().parent.parent.parent
BACKEND = ROOT / "backend"
VERSION = "0.1.0-SNAPSHOT"

# Secrets de test : publics, ils ne protègent rien.
HSM_TOKEN = "jeton-hsm-des-tests-python-0123456789abcdef"
HSM_MASTER_KEY = "a0" * 32
GATEWAY_TOKEN = "jeton-passerelle-des-tests-python-0123456789"
BOOTSTRAP_CODE = "code-d-initialisation-des-tests-0123456789"

_built = False


def build_services() -> None:
    """Construit les jars des trois serveurs (sans rejouer les tests Java), une fois par session."""
    global _built
    if _built:
        return
    mvnw = "mvnw.cmd" if os.name == "nt" else "./mvnw"
    subprocess.run(
        [mvnw, "-B", "-ntp", "-q", "-pl", "hsm-simulator,signing-gateway,workflow-server", "-am", "package", "-DskipTests"],
        cwd=BACKEND,
        check=True,
    )
    _built = True


def jar(module: str) -> Path:
    return BACKEND / module / "target" / f"{module}-{VERSION}.jar"


def free_port() -> int:
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        return probe.getsockname()[1]


class Process:
    """Un processus lancé pour un test, avec sa sortie dans un fichier."""

    def __init__(self, name: str, command: list, work_dir: Path, env: dict | None = None):
        work_dir.mkdir(parents=True, exist_ok=True)
        self.name = name
        self.log = work_dir / f"{name}-{time.monotonic_ns()}.log"
        self._output = self.log.open("w", encoding="utf-8")
        self.process = subprocess.Popen(command, env=env, stdout=self._output, stderr=subprocess.STDOUT)

    def output(self) -> str:
        if not self._output.closed:
            self._output.flush()
        return self.log.read_text(encoding="utf-8", errors="replace")

    def wait_for(self, url: str, timeout: float = 60.0) -> "Process":
        """Attend qu'une adresse réponde 200 ; échoue si le processus s'arrête avant."""
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if self.process.poll() is not None:
                raise RuntimeError(f"{self.name} s'est arrêté au démarrage :\n{self.output()[-3000:]}")
            try:
                if requests.get(url, timeout=1).status_code == 200:
                    return self
            except requests.RequestException:
                pass
            time.sleep(0.1)
        self.stop()
        raise RuntimeError(f"{self.name} n'a pas démarré à temps :\n{self.output()[-3000:]}")

    def wait_for_exit(self, timeout: float = 60.0) -> int:
        try:
            return self.process.wait(timeout)
        finally:
            self.stop()

    def kill(self) -> None:
        """Arrêt brutal (SIGKILL) : le processus n'a pas le temps de ranger quoi que ce soit."""
        if self.process.poll() is None:
            self.process.send_signal(signal.SIGKILL)
            self.process.wait(10)
        if not self._output.closed:
            self._output.close()

    def stop(self) -> None:
        if self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(20)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait(5)
        if not self._output.closed:
            self._output.close()


def _service_env(**secrets) -> dict:
    env = {k: v for k, v in os.environ.items() if not k.startswith(("HSM_", "GATEWAY_", "WORKFLOW_", "FLOWWALLET_"))}
    env.update({k: v for k, v in secrets.items() if v is not None})
    return env


def stop_leftover_postgres(data_dir: Path) -> None:
    """Arrête le PostgreSQL embarqué qu'un service tué brutalement aurait laissé derrière lui."""
    pid_file = data_dir / "postmaster.pid"
    if not pid_file.exists():
        return
    try:
        pid = int(pid_file.read_text().splitlines()[0])
        command = Path(f"/proc/{pid}/cmdline").read_bytes()
        if b"postgres" in command:
            os.kill(pid, signal.SIGTERM)
    except (OSError, ValueError, IndexError):
        pass


# --- Nœud Ethereum local ------------------------------------------------------------------------


class Anvil(Process):
    """Nœud Ethereum local (anvil)."""

    def __init__(self, work_dir: Path):
        self.port = free_port()
        self.url = f"http://127.0.0.1:{self.port}"
        super().__init__("anvil", ["anvil", "--port", str(self.port), "--silent"], work_dir)
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            try:
                self.rpc("eth_chainId")
                return
            except requests.RequestException:
                time.sleep(0.1)
        self.stop()
        raise RuntimeError("anvil n'a pas démarré : lancer « source ./env.sh »")

    def rpc(self, method: str, *params):
        answer = requests.post(self.url, json={"jsonrpc": "2.0", "id": 1, "method": method, "params": list(params)}, timeout=10).json()
        if "error" in answer:
            raise RuntimeError(f"{method} : {answer['error']}")
        return answer["result"]

    def balance(self, address: str) -> int:
        return int(self.rpc("eth_getBalance", address, "latest"), 16)

    def nonce(self, address: str) -> int:
        return int(self.rpc("eth_getTransactionCount", address, "pending"), 16)

    def fund(self, address: str, wei: int) -> None:
        self.rpc("anvil_setBalance", address, hex(wei))

    def set_automine(self, enabled: bool) -> None:
        self.rpc("evm_setAutomine", enabled)

    def mine(self) -> None:
        self.rpc("evm_mine")


class RpcProxy:
    """Relais JSON-RPC entre la passerelle et le nœud, qui peut retenir la diffusion.

    Il sert à couper la passerelle exactement entre l'enregistrement de la transaction signée et
    sa diffusion : quand ``hold_broadcast`` est vrai, la requête ``eth_sendRawTransaction`` n'est
    pas transmise au nœud ; ``broadcast_seen`` signale qu'elle est arrivée.
    """

    def __init__(self, target_url: str):
        self.target_url = target_url
        self.hold_broadcast = False
        self.broadcast_seen = threading.Event()
        self._release = threading.Event()
        proxy = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):  # noqa: N802 - nom imposé par la classe mère
                body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
                if proxy.hold_broadcast and b"eth_sendRawTransaction" in body:
                    proxy.broadcast_seen.set()
                    proxy._release.wait(60)
                    return  # la connexion est fermée sans réponse : la transaction n'atteint pas le nœud
                answer = requests.post(proxy.target_url, data=body, headers={"Content-Type": "application/json"}, timeout=30)
                self.send_response(answer.status_code)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(answer.content)))
                self.end_headers()
                self.wfile.write(answer.content)

            def log_message(self, format, *args):  # noqa: A002
                pass

        self._server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self._server.server_address[1]}"
        threading.Thread(target=self._server.serve_forever, daemon=True).start()

    def stop(self) -> None:
        self._release.set()
        self._server.shutdown()
        self._server.server_close()


# --- Services ---------------------------------------------------------------------------------------


class Hsm(Process):
    """HSM simulé."""

    def __init__(self, work_dir: Path):
        self.port = free_port()
        self.url = f"http://127.0.0.1:{self.port}"
        self.data_dir = work_dir / "hsm"
        env = _service_env(HSM_ACCESS_TOKEN=HSM_TOKEN, HSM_MASTER_KEY=HSM_MASTER_KEY, HSM_DATA_DIR=str(self.data_dir))
        super().__init__("hsm", ["java", "-jar", str(jar("hsm-simulator")), f"--server.port={self.port}"], work_dir, env)
        self.wait_for(f"{self.url}/hsm/v1/status")

    def journal(self) -> list:
        lines = (self.data_dir / "journal.jsonl").read_text(encoding="utf-8").splitlines()
        return [json.loads(line) for line in lines]


class Gateway(Process):
    """Passerelle de signature, avec sa base PostgreSQL embarquée."""

    def __init__(self, work_dir: Path, *, anchor: str | None, hsm_url: str, rpc_url: str, port: int | None = None,
                 token: str | None = GATEWAY_TOKEN, hsm_token: str | None = HSM_TOKEN, wait: bool = True,
                 allowed_origins: list | None = None):
        self.port = port or free_port()
        self.url = f"http://127.0.0.1:{self.port}"
        self.token = token
        self.data_dir = work_dir / "gateway" / "pg"
        env = _service_env(
            GATEWAY_ANCHOR=anchor, GATEWAY_ACCESS_TOKEN=token, GATEWAY_HSM_ACCESS_TOKEN=hsm_token,
            FLOWWALLET_DATABASE_DATA_DIR=str(self.data_dir),
        )
        command = [
            "java", "-jar", str(jar("signing-gateway")), f"--server.port={self.port}",
            f"--gateway.hsm.url={hsm_url}", f"--gateway.networks.local.rpc-url={rpc_url}",
            "--gateway.resume-interval-ms=300", "--gateway.resume-initial-delay-ms=300",
        ]
        if allowed_origins:
            command.append("--gateway.allowed-origins=" + ",".join(allowed_origins))
        super().__init__("gateway", command, work_dir, env)
        if wait:
            self.wait_for(f"{self.url}/gateway/v1/status")

    def call(self, method: str, path: str, body: dict | None = None, token: str | None = "default", timeout: float = 30):
        headers = {}
        if token == "default":
            token = self.token
        if token is not None:
            headers["Authorization"] = f"Bearer {token}"
        return requests.request(method, self.url + path, json=body, headers=headers, timeout=timeout)

    def execution(self, intent_hash: str) -> dict:
        return self.call("GET", f"/gateway/v1/executions/{intent_hash}").json()

    def wait_for_state(self, intent_hash: str, state: str, timeout: float = 30.0) -> dict:
        deadline = time.monotonic() + timeout
        last = None
        while time.monotonic() < deadline:
            last = self.execution(intent_hash)
            if last.get("state") == state:
                return last
            time.sleep(0.2)
        raise AssertionError(f"l'exécution n'a pas atteint {state} : {last}")

    def kill(self) -> None:
        super().kill()

    def stop(self) -> None:
        super().stop()
        stop_leftover_postgres(self.data_dir)


class WorkflowServer(Process):
    """Serveur de workflows, avec sa base PostgreSQL embarquée. Il ne reçoit aucun secret du HSM."""

    def __init__(self, work_dir: Path, *, gateway_url: str, gateway_token: str | None = GATEWAY_TOKEN,
                 bootstrap_code: str | None = BOOTSTRAP_CODE, wait: bool = True, port: int | None = None,
                 allowed_origins: list | None = None, public_url: str | None = None):
        self.port = port or free_port()
        self.url = f"http://127.0.0.1:{self.port}"
        # L'adresse sous laquelle les navigateurs joignent le serveur : c'est le « aud » d'une connexion.
        self.public_url = public_url or f"http://localhost:{self.port}"
        self.data_dir = work_dir / "workflow" / "pg"
        env = _service_env(
            WORKFLOW_GATEWAY_ACCESS_TOKEN=gateway_token, WORKFLOW_BOOTSTRAP_CODE=bootstrap_code,
            FLOWWALLET_DATABASE_DATA_DIR=str(self.data_dir),
        )
        command = [
            "java", "-jar", str(jar("workflow-server")), f"--server.port={self.port}",
            f"--workflow.gateway.url={gateway_url}", f"--workflow.public-url={self.public_url}",
            "--workflow.track-interval-ms=300",
        ]
        if allowed_origins:
            command.append("--workflow.allowed-origins=" + ",".join(allowed_origins))
        super().__init__("workflow", command, work_dir, env)
        if wait:
            self.wait_for(f"{self.url}/api/status")

    def call(self, method: str, path: str, body: dict | None = None, token: str | None = None, authorization: str | None = None):
        headers = {}
        if token is not None:
            headers["Authorization"] = f"Bearer {token}"
        if authorization is not None:
            headers["Authorization"] = authorization
        return requests.request(method, self.url + path, json=body, headers=headers, timeout=60)

    def stop(self) -> None:
        super().stop()
        stop_leftover_postgres(self.data_dir)
