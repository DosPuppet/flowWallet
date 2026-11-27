"""Processus détachés : les lancer, savoir s'ils tournent encore, les arrêter par leur numéro.

Un processus lancé ici survit à la commande qui l'a lancé. Pour pouvoir l'arrêter plus tard sans
jamais viser un autre processus, on garde son numéro **et** l'instant de son démarrage tel que le
noyau le donne : un numéro réattribué à un autre programme n'a pas le même instant.
"""

import json
import os
import signal
import subprocess
import time
from dataclasses import asdict, dataclass
from pathlib import Path

import requests

from .layout import LocalRunError


@dataclass
class Record:
    name: str
    pid: int
    started: int  # instant de démarrage du processus, en tics depuis le démarrage du système
    log: str


def _stat(pid: int) -> tuple | None:
    """(état, instant de démarrage) d'un processus, lus dans /proc ; ``None`` s'il n'existe pas."""
    try:
        fields = Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()
    except (OSError, IndexError):
        return None
    return fields[0], int(fields[19])


def alive(record: Record) -> bool:
    """Vrai si le processus enregistré tourne encore (et que c'est bien lui)."""
    stat = _stat(record.pid)
    return stat is not None and stat[1] == record.started and stat[0] != "Z"


def spawn(name: str, command: list, log: Path, env: dict) -> Record:
    """Lance un processus détaché, sortie ajoutée à son fichier."""
    log.parent.mkdir(parents=True, exist_ok=True)
    with log.open("ab") as output:
        output.write(f"\n--- lancement du {time.strftime('%d/%m/%Y %H:%M:%S')} ---\n".encode())
        output.flush()
        try:
            process = subprocess.Popen(command, env=env, stdin=subprocess.DEVNULL, stdout=output, stderr=subprocess.STDOUT,
                                       start_new_session=True)
        except FileNotFoundError as missing:
            raise LocalRunError(f"« {command[0]} » est introuvable : lancer d'abord « source ./env.sh ».") from missing
    stat = _stat(process.pid)
    return Record(name, process.pid, stat[1] if stat else 0, str(log))


def stop(record: Record, timeout: float = 30.0) -> None:
    """Arrête le processus enregistré, proprement puis de force ; ne fait rien si ce n'est plus lui."""
    if not alive(record):
        return
    os.kill(record.pid, signal.SIGTERM)
    deadline = time.monotonic() + timeout
    while alive(record) and time.monotonic() < deadline:
        _reap(record.pid)
        time.sleep(0.1)
    if alive(record):
        os.kill(record.pid, signal.SIGKILL)
        time.sleep(0.5)
        _reap(record.pid)


def _reap(pid: int) -> None:
    """Si le processus est un enfant de cette commande, recueille sa fin pour qu'il ne reste pas en attente."""
    try:
        os.waitpid(pid, os.WNOHANG)
    except ChildProcessError:
        pass


def wait_until(record: Record, ready, what: str, timeout: float = 90.0) -> None:
    """Attend que ``ready()`` soit vrai ; échoue si le processus s'arrête avant, en montrant la fin de sa sortie."""
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        _reap(record.pid)
        if not alive(record):
            raise LocalRunError(f"{what} s'est arrêté au démarrage. Fin de {record.log} :\n{tail(record.log)}")
        try:
            if ready():
                return
        except (requests.RequestException, ValueError, KeyError):
            pass
        time.sleep(0.2)
    raise LocalRunError(f"{what} ne répond pas après {timeout:.0f} s. Fin de {record.log} :\n{tail(record.log)}")


def tail(log: str, lines: int = 25) -> str:
    try:
        return "\n".join(Path(log).read_text(encoding="utf-8", errors="replace").splitlines()[-lines:])
    except OSError:
        return "(sortie illisible)"


class Registry:
    """Les processus lancés, gardés dans un fichier pour les commandes suivantes."""

    def __init__(self, file: Path):
        self.file = file
        self.records = {}
        if file.exists():
            self.records = {entry["name"]: Record(**entry) for entry in json.loads(file.read_text(encoding="utf-8"))}

    def running(self, name: str) -> Record | None:
        record = self.records.get(name)
        return record if record and alive(record) else None

    def add(self, record: Record) -> None:
        self.records[record.name] = record
        self._save()

    def remove(self, name: str) -> None:
        self.records.pop(name, None)
        self._save()

    def _save(self) -> None:
        self.file.parent.mkdir(parents=True, exist_ok=True)
        self.file.write_text(json.dumps([asdict(record) for record in self.records.values()], indent=2) + "\n", encoding="utf-8")
