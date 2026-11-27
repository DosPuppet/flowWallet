"""Où le lancement local range ses données, sur quels ports il écoute, et avec quels secrets.

Tout est sous un seul dossier (``var/`` à la racine du dépôt, hors git) :

    run/secrets.json     les secrets des services, créés au premier lancement, lisibles du seul propriétaire
    run/state.json       ce qui a été décidé au premier lancement : mode, ports, postes, ancre
    run/processes.json   les processus lancés, pour pouvoir les arrêter par leur numéro
    run/logs/            la sortie de chaque processus
    run/artifacts/       la copie des constructions sur laquelle tourne la version locale
    anvil/state.json     l'état du nœud Ethereum local
    hsm/                 magasin de clés et journal du HSM simulé
    gateway/pg, workflow/pg   les deux bases PostgreSQL embarquées
    demo/cles/           fichiers de clé du jeu de démonstration
"""

import json
import os
import secrets
from dataclasses import asdict, dataclass, field
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
DEFAULT_VAR = ROOT / "var"

# Ports de la version locale (docs/EXPLOITATION.md) ; un décalage s'y ajoute pour les tests.
ANVIL_PORT, WORKFLOW_PORT, GATEWAY_PORT, HSM_PORT = 8545, 8081, 8082, 8083
WALLET_PORT, DESIGNER_PORT = 4200, 4201

# Personnages du jeu de démonstration, dans l'ordre de leurs postes.
DEMO_ADMINS = ("alice", "albert")
DEMO_USERS = ("bruno", "chloe", "david", "emma", "fanny")


class LocalRunError(Exception):
    """Une erreur à dire telle quelle à la personne qui lance la commande."""


@dataclass
class State:
    """Ce qui est décidé au premier lancement et vaut pour les suivants."""

    mode: str = "empty"  # « empty » : mise en service à l'écran ; « demo » : jeu de démonstration
    offset: int = 0
    wallets: int = 1
    designers: int = 1
    anchor: str | None = None
    demo: dict = field(default_factory=dict)


@dataclass(frozen=True)
class Secrets:
    """Les secrets d'exploitation. Chaque service ne reçoit que les siens."""

    hsm_access_token: str
    hsm_master_key: str
    gateway_access_token: str
    bootstrap_code: str


class Layout:
    """Chemins, ports et adresses d'un lancement local."""

    def __init__(self, var: Path, state: State):
        self.var, self.state = var, state
        self.run = var / "run"
        self.logs = self.run / "logs"
        self.secrets_file = self.run / "secrets.json"
        self.state_file = self.run / "state.json"
        self.processes_file = self.run / "processes.json"
        self.artifacts = self.run / "artifacts"
        self.anvil_state = var / "anvil" / "state.json"
        self.hsm_dir = var / "hsm"
        self.gateway_db = var / "gateway" / "pg"
        self.workflow_db = var / "workflow" / "pg"
        self.demo_keys = var / "demo" / "cles"

    # --- Ports et adresses ---------------------------------------------------------------------
    # Les services écoutent sur 127.0.0.1 ; les navigateurs les joignent par « localhost », et
    # c'est sous ce nom que les origines des applications sont admises par les serveurs.

    def port(self, base: int) -> int:
        return base + self.state.offset

    @property
    def rpc_url(self) -> str:
        return f"http://127.0.0.1:{self.port(ANVIL_PORT)}"

    @property
    def hsm_url(self) -> str:
        return f"http://127.0.0.1:{self.port(HSM_PORT)}"

    @property
    def gateway_url(self) -> str:
        return f"http://127.0.0.1:{self.port(GATEWAY_PORT)}"

    @property
    def api_url(self) -> str:
        return f"http://127.0.0.1:{self.port(WORKFLOW_PORT)}"

    @property
    def public_api_url(self) -> str:
        """L'adresse du serveur de workflows vue des navigateurs : le destinataire d'une connexion."""
        return f"http://localhost:{self.port(WORKFLOW_PORT)}"

    @property
    def public_gateway_url(self) -> str:
        return f"http://localhost:{self.port(GATEWAY_PORT)}"

    def seats(self) -> list:
        """Les postes : (nom du processus, application, port, adresse). Un poste est une origine web, donc une clé."""
        seats = []
        for app, base, count in (("wallet", WALLET_PORT, self.state.wallets), ("designer", DESIGNER_PORT, self.state.designers)):
            for index in range(count):
                port = self.port(base) + 2 * index
                seats.append((f"{app}-{index}", app, port, f"http://localhost:{port}"))
        return seats

    def origins(self) -> list:
        return [url for _, _, _, url in self.seats()]

    def demo_seats(self) -> dict:
        """Dans le jeu de démonstration, le poste proposé à chaque personnage."""
        wallets = [url for _, app, _, url in self.seats() if app == "wallet"]
        designers = [url for _, app, _, url in self.seats() if app == "designer"]
        seats = {name: designers[index % len(designers)] for index, name in enumerate(DEMO_ADMINS)}
        seats.update({name: wallets[index % len(wallets)] for index, name in enumerate(DEMO_USERS)})
        return seats

    # --- État et secrets -----------------------------------------------------------------------

    def save_state(self) -> None:
        self.run.mkdir(parents=True, exist_ok=True)
        self.state_file.write_text(json.dumps(asdict(self.state), indent=2) + "\n", encoding="utf-8")

    def secrets(self) -> Secrets:
        """Lit les secrets ; les crée au premier lancement, dans un fichier réservé à son propriétaire."""
        if not self.secrets_file.exists():
            self.run.mkdir(parents=True, exist_ok=True)
            os.chmod(self.run, 0o700)
            created = Secrets(
                hsm_access_token=secrets.token_hex(24),
                hsm_master_key=secrets.token_hex(32),
                gateway_access_token=secrets.token_hex(24),
                bootstrap_code=secrets.token_hex(24),
            )
            handle = os.open(self.secrets_file, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(handle, "w", encoding="utf-8") as file:
                json.dump(asdict(created), file, indent=2)
                file.write("\n")
        return Secrets(**json.loads(self.secrets_file.read_text(encoding="utf-8")))


def load(var: Path) -> Layout | None:
    """Le lancement local déjà installé dans ce dossier, s'il y en a un."""
    state_file = var / "run" / "state.json"
    if not state_file.exists():
        return None
    return Layout(var, State(**json.loads(state_file.read_text(encoding="utf-8"))))
