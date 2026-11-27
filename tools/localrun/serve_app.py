"""Sert une application construite (wallet ou concepteur) sur un port, jusqu'à son arrêt.

Lancé comme un processus par le lancement local, une fois par poste :

    python tools/localrun/serve_app.py wallet --dir var/run/artifacts/wallet --port 4200 \\
        --api-url http://localhost:8081 --gateway-url http://localhost:8082
"""

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from proof.webapps import make_server  # noqa: E402 - après l'ajout du dossier de l'outillage au chemin


def main() -> None:
    parser = argparse.ArgumentParser(description="Sert une application construite sur un port local.")
    parser.add_argument("app", choices=("wallet", "designer"))
    parser.add_argument("--dir", type=Path, help="dossier des fichiers construits (défaut : frontend/dist)")
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--api-url", required=True)
    parser.add_argument("--gateway-url", required=True)
    options = parser.parse_args()
    server = make_server(options.app, api_url=options.api_url, gateway_url=options.gateway_url, port=options.port, directory=options.dir)
    print(f"{options.app} servi sur http://localhost:{options.port}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
