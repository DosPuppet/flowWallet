"""Construit et sert les deux applications web, pour les tests dans le navigateur et le lancement local.

Chaque application est servie telle qu'elle sera livrée (les fichiers de ``ng build``), sur sa
propre origine, avec un ``config.json`` qui donne les adresses des serveurs du test.
"""

import functools
import http.server
import json
import os
import subprocess
import threading
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
FRONTEND = ROOT / "frontend"

_built = False


def build_apps() -> None:
    """Construit le wallet et le concepteur, une fois par session."""
    global _built
    if _built:
        return
    npx = "npx.cmd" if os.name == "nt" else "npx"
    for app in ("wallet", "designer"):
        subprocess.run([npx, "ng", "build", app], cwd=FRONTEND, check=True, capture_output=True)
    _built = True


class _Handler(http.server.SimpleHTTPRequestHandler):
    """Sert les fichiers de l'application ; toute autre adresse rend la page d'entrée (routes de l'application)."""

    config = b"{}"

    def do_GET(self):  # noqa: N802 - nom imposé par la classe mère
        path = self.path.split("?")[0]
        if path == "/config.json":
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(self.config)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(self.config)
            return
        if not Path(self.translate_path(path)).is_file():
            self.path = "/index.html"
        super().do_GET()

    def log_message(self, format, *args):  # noqa: A002
        pass


def make_server(name: str, *, api_url: str, gateway_url: str, port: int = 0, directory: Path | None = None) -> http.server.ThreadingHTTPServer:
    """Le serveur de fichiers d'une application construite, à l'écoute de 127.0.0.1 ; ``port`` nul : un port libre.

    ``directory`` : les fichiers à servir, s'ils ne sont pas ceux de ``frontend/dist``.
    """
    directory = directory or FRONTEND / "dist" / name / "browser"
    if not (directory / "index.html").is_file():
        raise RuntimeError(f"l'application {name} n'est pas construite : (cd frontend && ng build {name})")
    handler = type("Handler", (_Handler,), {"config": json.dumps({"apiUrl": api_url, "gatewayUrl": gateway_url}).encode()})
    return http.server.ThreadingHTTPServer(("127.0.0.1", port), functools.partial(handler, directory=str(directory)))


class WebApp:
    """Une application servie sur sa propre origine, le temps d'un test."""

    def __init__(self, name: str, *, api_url: str, gateway_url: str):
        build_apps()
        self._server = make_server(name, api_url=api_url, gateway_url=gateway_url)
        self.url = f"http://127.0.0.1:{self._server.server_address[1]}"
        threading.Thread(target=self._server.serve_forever, daemon=True).start()

    def stop(self) -> None:
        self._server.shutdown()
        self._server.server_close()
