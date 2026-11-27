"""Démarrer, arrêter et décrire la version locale du prototype.

Ordre de lancement : le nœud Ethereum, le HSM simulé, la passerelle (si son ancre est connue), le
serveur de workflows, puis un serveur de fichiers par poste. Chaque service ne reçoit que ses
propres secrets ; la passerelle est seule à recevoir le jeton du HSM.

Deux modes, choisis au premier lancement :

- vide : rien n'est préparé. Les administrateurs créent leur clé et signent la version initiale à
  l'écran ; l'exploitant inscrit ensuite l'empreinte lue à l'écran comme ancre de la passerelle
  (``set_anchor``), qui ne démarre qu'à ce moment-là ;
- démonstration : le jeu de démonstration du plan est mis en place par l'API, avec les clés de
  test publiques, et le compte est alimenté sur le nœud local.
"""

import os
import re
import shutil
import socket
import sys
from pathlib import Path

import requests

from . import processes
from .layout import (ANVIL_PORT, DEMO_ADMINS, DEMO_USERS, GATEWAY_PORT, HSM_PORT, WORKFLOW_PORT, Layout, LocalRunError,
                     State, load)

ETH = 10**18
# Premier compte de départ d'anvil : il détient des ETH de test et le nœud signe pour lui.
ANVIL_FUNDER = "0xf39fd6e51aad88f6f4ce6ab8827279cfffb92266"
DEMO_FUNDING_ETH = 10
SERVE_APP = Path(__file__).resolve().parent / "serve_app.py"
MODULES = ("hsm-simulator", "signing-gateway", "workflow-server")


def _env(**own) -> dict:
    """L'environnement d'un service : celui de la commande, sans aucun secret, plus les siens."""
    env = {k: v for k, v in os.environ.items() if not k.startswith(("HSM_", "GATEWAY_", "WORKFLOW_", "FLOWWALLET_"))}
    env.update(own)
    return env


def _rpc(layout: Layout, method: str, *params):
    answer = requests.post(layout.rpc_url, json={"jsonrpc": "2.0", "id": 1, "method": method, "params": list(params)}, timeout=10).json()
    if "error" in answer:
        raise LocalRunError(f"le nœud a refusé {method} : {answer['error'].get('message', answer['error'])}")
    return answer["result"]


def _get(url: str):
    return requests.get(url, timeout=3)


def _port_taken(port: int) -> bool:
    """Vrai si un programme écoute déjà sur ce port.

    On essaie de prendre le port plutôt que de s'y connecter : sous WSL en réseau « miroir », une
    connexion à un port local où rien n'écoute n'est pas refusée, elle attend.
    """
    with socket.socket() as probe:
        probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            probe.bind(("127.0.0.1", port))
        except OSError:
            return True
    return False


# --- Démarrer -------------------------------------------------------------------------------------


def start(var: Path, *, demo: bool, build: bool, offset: int | None, wallets: int | None, designers: int | None, say=print) -> Layout:
    """Lance ce qui ne tourne pas encore. Au premier lancement, fixe le mode et crée les secrets."""
    layout = load(var)
    if layout is None:
        state = State(mode="demo" if demo else "empty", offset=offset or 0,
                      wallets=wallets or (len(DEMO_USERS) if demo else 1),
                      designers=designers or (len(DEMO_ADMINS) if demo else 1))
        layout = Layout(var, state)
    else:
        state = layout.state
        if demo and state.mode != "demo":
            raise LocalRunError("Cette installation locale a été créée sans le jeu de démonstration : « reset » d'abord pour repartir de zéro.")
        if offset is not None and offset != state.offset:
            raise LocalRunError("Les ports sont fixés au premier lancement : « reset » d'abord pour en changer.")
        if state.mode == "demo" and not state.demo.get("seeded"):
            raise LocalRunError("La mise en place du jeu de démonstration avait été interrompue : « reset --yes », puis « start --demo ».")
        seats = (wallets or state.wallets, designers or state.designers)
        if seats != (state.wallets, state.designers) and _anything_running(layout):
            # Les serveurs en marche n'admettent que les origines des postes avec lesquels ils ont été lancés.
            raise LocalRunError("Le nombre de postes ne se change pas pendant que la version locale tourne : « stop » d'abord.")
        state.wallets, state.designers = seats
    if state.wallets < 1 or state.designers < 1:
        raise LocalRunError("Il faut au moins un poste de wallet et un poste de concepteur.")

    from proof import stack, webapps  # construction des jars et des applications : la même que pour les tests

    # La version locale tourne sur sa propre copie des constructions : reconstruire le dépôt ou
    # lancer les tests pendant qu'elle tourne ne lui retire rien. La copie n'est refaite que
    # lorsque plus rien ne tourne.
    registry = processes.Registry(layout.processes_file)
    if _anything_running(layout):
        if build:
            say("Des processus tournent déjà : rien n'est reconstruit (« stop », puis « start », pour reconstruire).")
    else:
        if build:
            say("Construction des trois serveurs et des deux applications…")
            stack.build_services()
            webapps.build_apps()
        sources = {f"{module}.jar": stack.jar(module) for module in MODULES}
        sources.update({app: webapps.FRONTEND / "dist" / app / "browser" for app in ("wallet", "designer")})
        missing = [str(path) for path in sources.values() if not (path / "index.html" if path.suffix != ".jar" else path).is_file()]
        if missing:
            raise LocalRunError("Il manque des constructions (relancer sans --no-build) :\n  " + "\n  ".join(missing))
        layout.artifacts.mkdir(parents=True, exist_ok=True)
        for name, source in sources.items():
            target = layout.artifacts / name
            if source.is_dir():
                shutil.rmtree(target, ignore_errors=True)
                shutil.copytree(source, target)
            else:
                shutil.copy2(source, target)

    def jar(module: str) -> str:
        return str(layout.artifacts / f"{module}.jar")

    secrets = layout.secrets()
    layout.save_state()

    def ensure(name: str, port: int, command: list, env: dict, ready, what: str) -> None:
        if registry.running(name):
            return
        if _port_taken(port):
            raise LocalRunError(f"Le port {port} est déjà pris : {what} ne peut pas démarrer. Un autre programme l'utilise, "
                                "ou un lancement précédent n'a pas été arrêté (« stop »).")
        say(f"Lancement : {what}")
        record = processes.spawn(name, command, layout.logs / f"{name}.log", env)
        registry.add(record)
        processes.wait_until(record, ready, what)

    # 1. Le nœud Ethereum local, dont l'état est gardé d'un lancement à l'autre.
    layout.anvil_state.parent.mkdir(parents=True, exist_ok=True)
    ensure("anvil", layout.port(ANVIL_PORT),
           ["anvil", "--port", str(layout.port(ANVIL_PORT)), "--state", str(layout.anvil_state), "--state-interval", "1", "--silent"],
           _env(), lambda: _rpc(layout, "eth_chainId") is not None, f"le nœud Ethereum local (port {layout.port(ANVIL_PORT)})")

    # 2. Le HSM simulé : lui seul reçoit la clé maîtresse.
    ensure("hsm", layout.port(HSM_PORT),
           ["java", "-jar", jar("hsm-simulator"), f"--server.port={layout.port(HSM_PORT)}"],
           _env(HSM_ACCESS_TOKEN=secrets.hsm_access_token, HSM_MASTER_KEY=secrets.hsm_master_key, HSM_DATA_DIR=str(layout.hsm_dir)),
           lambda: _get(f"{layout.hsm_url}/hsm/v1/status").status_code == 200, f"le HSM simulé (port {layout.port(HSM_PORT)})")

    # 3. Jeu de démonstration, première fois : la version initiale est signée ici, son empreinte est l'ancre.
    seeding = None
    if state.mode == "demo" and not state.demo.get("seeded"):
        from proof.scenario import Scenario, content_hash

        scenario = Scenario()
        initial = scenario.initial()
        state.anchor = content_hash(initial)
        layout.save_state()
        seeding = (scenario, initial)

    def ensure_gateway() -> None:
        ensure("gateway", layout.port(GATEWAY_PORT),
               ["java", "-jar", jar("signing-gateway"), f"--server.port={layout.port(GATEWAY_PORT)}",
                f"--gateway.hsm.url={layout.hsm_url}", f"--gateway.networks.local.rpc-url={layout.rpc_url}",
                "--gateway.allowed-origins=" + ",".join(layout.origins())],
               _env(GATEWAY_ANCHOR=state.anchor, GATEWAY_ACCESS_TOKEN=secrets.gateway_access_token,
                    GATEWAY_HSM_ACCESS_TOKEN=secrets.hsm_access_token, FLOWWALLET_DATABASE_DATA_DIR=str(layout.gateway_db)),
               lambda: _get(f"{layout.gateway_url}/gateway/v1/status").status_code == 200,
               f"la passerelle de signature (port {layout.port(GATEWAY_PORT)})")

    # 4. La passerelle ne démarre pas sans son ancre.
    if state.anchor:
        ensure_gateway()

    # 5. Le serveur de workflows : ni clé maîtresse, ni jeton du HSM.
    ensure("workflow", layout.port(WORKFLOW_PORT),
           ["java", "-jar", jar("workflow-server"), f"--server.port={layout.port(WORKFLOW_PORT)}",
            f"--workflow.gateway.url={layout.gateway_url}", f"--workflow.public-url={layout.public_api_url}",
            "--workflow.allowed-origins=" + ",".join(layout.origins())],
           _env(WORKFLOW_GATEWAY_ACCESS_TOKEN=secrets.gateway_access_token, WORKFLOW_BOOTSTRAP_CODE=secrets.bootstrap_code,
                FLOWWALLET_DATABASE_DATA_DIR=str(layout.workflow_db)),
           lambda: _get(f"{layout.api_url}/api/status").status_code == 200, f"le serveur de workflows (port {layout.port(WORKFLOW_PORT)})")

    # 6. Un serveur de fichiers par poste : chaque poste est une origine web, donc un rangement de clé.
    for name, app, port, url in layout.seats():
        ensure(name, port,
               [sys.executable, str(SERVE_APP), app, "--dir", str(layout.artifacts / app), "--port", str(port),
                "--api-url", layout.public_api_url, "--gateway-url", layout.public_gateway_url],
               _env(), lambda port=port: _get(f"http://127.0.0.1:{port}/config.json").status_code == 200,
               f"{'le wallet' if app == 'wallet' else 'le concepteur'} sur {url}")

    # 7. Jeu de démonstration, première fois : enrôlements, initialisation, configuration publiée, compte alimenté.
    if seeding:
        from proof import demo

        say("Mise en place du jeu de démonstration…")
        scenario, initial = seeding
        seeded = demo.seed(layout.api_url, secrets.bootstrap_code, scenario, initial)
        demo.write_key_files(scenario, layout.demo_keys)
        fund(layout, seeded.account, DEMO_FUNDING_ETH)
        state.demo = {"seeded": True, "account": seeded.account, "password": demo.KEY_PASSWORD}
        layout.save_state()
    return layout


def _anything_running(layout: Layout) -> bool:
    return any(processes.alive(record) for record in processes.Registry(layout.processes_file).records.values())


def set_anchor(var: Path, anchor: str, say=print) -> Layout:
    """Inscrit l'ancre de la passerelle et la lance. L'ancre ne se change plus une fois la configuration en place."""
    layout = _installed(var)
    anchor = anchor.strip().lower()
    if not re.fullmatch(r"[0-9a-f]{64}", anchor):
        raise LocalRunError("Une ancre est une empreinte : 64 chiffres hexadécimaux, tels que le concepteur les affiche.")
    registry = processes.Registry(layout.processes_file)
    if not registry.running("workflow"):
        raise LocalRunError("La version locale n'est pas lancée : « start » d'abord.")
    if layout.state.anchor == anchor and registry.running("gateway"):
        say("Cette ancre est déjà celle de la passerelle.")
        return layout
    if layout.state.anchor and layout.state.anchor != anchor:
        if _head(layout) is not None or layout.state.mode == "demo":
            raise LocalRunError("La passerelle a déjà une configuration qui part d'une autre ancre : elle ne se change plus. "
                                "Pour repartir de zéro : « reset --yes ».")
        say("L'ancre précédente n'avait rien fait accepter : elle est remplacée.")
    gateway = registry.running("gateway")
    if gateway:
        processes.stop(gateway)
        _stop_leftover_postgres(layout)
    layout.state.anchor = anchor
    layout.save_state()
    return start(var, demo=False, build=False, offset=None, wallets=None, designers=None, say=say)


# --- Arrêter, effacer -------------------------------------------------------------------------------


def stop(var: Path, say=print) -> None:
    layout = load(var)
    if layout is None:
        say("Rien à arrêter : aucune version locale dans ce dossier.")
        return
    registry = processes.Registry(layout.processes_file)
    order = [name for name, _, _, _ in layout.seats()] + ["workflow", "gateway", "hsm", "anvil"]
    # Les postes enregistrés lors d'un lancement précédent (nombre de postes différent) s'arrêtent aussi.
    order = [name for name in registry.records if name not in order] + order
    stopped = 0
    for name in order:
        record = registry.records.get(name)
        if record is None:
            continue
        if processes.alive(record):
            processes.stop(record)
            stopped += 1
        registry.remove(name)
    _stop_leftover_postgres(layout)
    say(f"{stopped} processus arrêté(s)." if stopped else "Rien ne tournait.")


def _stop_leftover_postgres(layout: Layout) -> None:
    from proof import stack

    for data_dir in (layout.gateway_db, layout.workflow_db):
        stack.stop_leftover_postgres(data_dir)


def reset(var: Path, say=print) -> None:
    """Arrête tout et efface les données locales : clés des comptes, bases, chaîne locale, secrets."""
    layout = load(var)
    stop(var, say)
    for name in ("run", "anvil", "hsm", "gateway", "workflow", "demo"):
        shutil.rmtree(var / name, ignore_errors=True)
    if layout is not None:
        say(f"Données locales effacées sous {var}.")


# --- Nœud local : alimenter, lire un solde ----------------------------------------------------------


def _installed(var: Path) -> Layout:
    layout = load(var)
    if layout is None:
        raise LocalRunError("Aucune version locale dans ce dossier : « start » d'abord.")
    return layout


def _address(text: str) -> str:
    address = text.strip().lower()
    if not re.fullmatch(r"0x[0-9a-f]{40}", address):
        raise LocalRunError("Une adresse fait 0x suivi de 40 chiffres hexadécimaux.")
    return address


def fund(layout: Layout, address: str, eth: float) -> int:
    """Envoie des ETH de test à une adresse, depuis un compte de départ du nœud local. Rend le nouveau solde, en wei."""
    address = _address(address)
    wei = int(round(eth * 10**6)) * 10**12
    if wei <= 0:
        raise LocalRunError("Le montant doit être strictement positif.")
    _rpc(layout, "eth_sendTransaction", {"from": ANVIL_FUNDER, "to": address, "value": hex(wei)})
    return balance(layout, address)


def balance(layout: Layout, address: str) -> int:
    return int(_rpc(layout, "eth_getBalance", _address(address), "latest"), 16)


def fund_command(var: Path, address: str, eth: float) -> int:
    return fund(_installed(var), address, eth)


def balance_command(var: Path, address: str) -> int:
    return balance(_installed(var), address)


# --- Décrire ----------------------------------------------------------------------------------------


def _head(layout: Layout) -> dict | None:
    """La version courante selon la passerelle, ou ``None`` si elle n'en a pas ou ne répond pas."""
    try:
        answer = _get(f"{layout.gateway_url}/gateway/v1/config/head")
        return answer.json() if answer.status_code == 200 else None
    except (requests.RequestException, ValueError):
        return None


def status(var: Path) -> dict:
    """L'état de la version locale, sous une forme que la commande affiche ou rend en JSON."""
    layout = load(var)
    if layout is None:
        return {"installed": False, "var": str(var)}
    registry = processes.Registry(layout.processes_file)
    state = layout.state
    services = {}
    for name, port in (("anvil", ANVIL_PORT), ("hsm", HSM_PORT), ("gateway", GATEWAY_PORT), ("workflow", WORKFLOW_PORT)):
        record = registry.running(name)
        services[name] = {"running": record is not None, "pid": record.pid if record else None, "port": layout.port(port)}
    seats = []
    for name, app, port, url in layout.seats():
        record = registry.running(name)
        seats.append({"name": name, "app": app, "url": url, "running": record is not None, "pid": record.pid if record else None})
    bootstrap = None
    if services["workflow"]["running"]:
        try:
            bootstrap = _get(f"{layout.api_url}/api/bootstrap").json()
        except (requests.RequestException, ValueError):
            bootstrap = None
    head = _head(layout) if services["gateway"]["running"] else None
    result = {
        "installed": True, "var": str(var), "mode": state.mode, "anchor": state.anchor,
        "running": any(service["running"] for service in services.values()) or any(seat["running"] for seat in seats),
        "services": services, "seats": seats, "logs": str(layout.logs),
        "bootstrap": bootstrap, "head": {"seq": head["seq"], "hash": head["hash"]} if head else None,
        "secretsFile": str(layout.secrets_file),
    }
    if state.mode == "demo" and state.demo.get("seeded"):
        seats_by_person = layout.demo_seats()
        account = state.demo["account"]
        result["demo"] = {
            "password": state.demo["password"], "account": account,
            "balanceWei": str(balance(layout, account)) if services["anvil"]["running"] else None,
            "people": [{"name": name, "role": "administrateur" if name in DEMO_ADMINS else "utilisateur",
                        "url": seats_by_person[name], "keyFile": str(layout.demo_keys / f"{name}.keyfile.json")}
                       for name in DEMO_ADMINS + DEMO_USERS],
        }
    return result
