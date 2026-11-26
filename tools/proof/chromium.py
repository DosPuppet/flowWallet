"""Pilote la page de preuve dans Chromium (Playwright).

La page (``frontend/proof-harness``) expose les fonctions de la bibliothèque TypeScript partagée ;
elle est servie sur ``http://localhost``, origine que le navigateur traite comme sécurisée :
WebCrypto y est disponible sans certificat.
"""

import functools
import http.server
import os
import subprocess
import threading
from pathlib import Path

from playwright.sync_api import Browser, sync_playwright

ROOT = Path(__file__).resolve().parent.parent.parent
FRONTEND = ROOT / "frontend"
HARNESS_DIR = FRONTEND / "dist" / "proof-harness"


class _QuietHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, format, *args):  # noqa: A002 - signature imposée par la classe mère
        pass


def build_harness() -> None:
    """Reconstruit la page de preuve à partir des sources TypeScript."""
    npm = "npm.cmd" if os.name == "nt" else "npm"
    subprocess.run([npm, "run", "--silent", "build:proof-harness"], cwd=FRONTEND, check=True)


class ChromiumHarness:
    """Page de preuve ouverte dans Chromium.

    ``browser`` : un navigateur Playwright déjà lancé (celui de pytest-playwright dans les tests) ;
    sans lui, la classe lance le sien.
    """

    def __init__(self, browser: Browser | None = None):
        self._browser = browser
        self._playwright = None
        self._server = None
        self._context = None
        self.page = None

    def __enter__(self):
        build_harness()
        handler = functools.partial(_QuietHandler, directory=str(HARNESS_DIR))
        self._server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
        threading.Thread(target=self._server.serve_forever, daemon=True).start()
        if self._browser is None:
            self._playwright = sync_playwright().start()
            self._browser = self._playwright.chromium.launch()
        self._context = self._browser.new_context()
        self.page = self._context.new_page()
        self.page.goto(f"http://localhost:{self._server.server_address[1]}/index.html")
        self.page.wait_for_function("() => typeof window.custodyProof === 'object'")
        return self

    def __exit__(self, *exc):
        if self._context is not None:
            self._context.close()
        if self._playwright is not None:
            self._browser.close()
            self._playwright.stop()
        if self._server is not None:
            self._server.shutdown()
            self._server.server_close()

    def call(self, function: str, args: dict | None = None):
        """Appelle une fonction de ``window.custodyProof`` et rend son résultat."""
        return self.page.evaluate(
            "([name, args]) => window.custodyProof[name](args)", [function, args or {}]
        )
