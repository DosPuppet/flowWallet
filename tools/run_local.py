"""Version locale du prototype : tout démarrer, tout arrêter.

Depuis la racine du dépôt, après « source ./env.sh » :

    python tools/run_local.py start --demo     démarre tout, avec le jeu de démonstration
    python tools/run_local.py start            démarre tout, sans rien préparer : mise en service à l'écran
    python tools/run_local.py status           dit ce qui tourne, à quelles adresses
    python tools/run_local.py stop             arrête tout ; les données restent sous var/
    python tools/run_local.py anchor <empreinte>     inscrit l'ancre de la passerelle (mise en service à l'écran)
    python tools/run_local.py fund <adresse> [ETH]   alimente une adresse sur le nœud local
    python tools/run_local.py balance <adresse>      lit un solde sur le nœud local
    python tools/run_local.py reset --yes      arrête tout et efface les données locales

Le mode (démonstration ou non) est choisi au premier « start » ; les suivants reprennent où l'on
en était. Le détail est dans docs/EXPLOITATION.md et docs/DEMONSTRATION.md.
"""

import argparse
import json
import os
import sys
from pathlib import Path

from localrun import launcher
from localrun.layout import DEFAULT_VAR, LocalRunError

WEI = 10**18


def eth(wei: int | str) -> str:
    """Des wei écrits en ETH, à la française."""
    whole, fraction = divmod(int(wei), WEI)
    digits = f"{fraction:018d}".rstrip("0")
    return f"{whole},{digits}" if digits else str(whole)


def show(status: dict) -> None:
    """Écrit l'état de la version locale pour la personne qui la lance."""
    if not status["installed"]:
        print(f"Aucune version locale sous {status['var']}. Pour commencer : python tools/run_local.py start --demo")
        return
    names = {"anvil": "Nœud Ethereum local", "hsm": "HSM simulé", "gateway": "Passerelle de signature", "workflow": "Serveur de workflows"}
    mode = "jeu de démonstration" if status["mode"] == "demo" else "mise en service à l'écran"
    print(f"Version locale ({mode}) — données sous {status['var']}")
    print()
    for key, label in names.items():
        service = status["services"][key]
        state = f"en marche, processus {service['pid']}" if service["running"] else "arrêté"
        print(f"  {label:<26} port {service['port']:<6} {state}")
    for seat in status["seats"]:
        label = "Wallet" if seat["app"] == "wallet" else "Concepteur"
        print(f"  {label:<26} {seat['url']:<28} {'en marche' if seat['running'] else 'arrêté'}")
    print()
    if not status["running"]:
        print("Tout est arrêté. Pour relancer : python tools/run_local.py start")
        return

    head, bootstrap = status["head"], status["bootstrap"] or {}
    if head:
        print(f"Configuration courante : version {head['seq']}, empreinte {head['hash']}")
    if status["anchor"]:
        print(f"Ancre de la passerelle : {status['anchor']}")

    if status["mode"] == "demo" and "demo" in status:
        demo = status["demo"]
        print()
        print("Jeu de démonstration — une personne par poste. À la page « Première connexion » de son poste,")
        print("chacun importe son fichier de clé, avec le mot de passe ci-dessous.")
        print()
        for person in demo["people"]:
            print(f"  {person['name']:<8} {person['role']:<15} {person['url']:<24} {person['keyFile']}")
        print()
        print(f"  Mot de passe des clés : {demo['password']}")
        balance = f"{eth(demo['balanceWei'])} ETH" if demo["balanceWei"] is not None else "nœud arrêté"
        print(f"  Compte du workflow    : {demo['account']} — {balance}")
        distro = os.environ.get("WSL_DISTRO_NAME")
        if distro:
            folder = str(Path(demo["people"][0]["keyFile"]).parent).replace("/", "\\")
            print(f"  Depuis un navigateur Windows, les fichiers de clé sont sous \\\\wsl.localhost\\{distro}{folder}")
        print("  Ces clés sont publiques : démonstration seulement. Le déroulé est dans docs/DEMONSTRATION.md.")
    elif bootstrap.get("state") != "INITIALIZED":
        print()
        if not status["services"]["gateway"]["running"]:
            print("Mise en service (docs/EXPLOITATION.md, « Mise en service à l'écran ») :")
            print(f"  1. Le code d'initialisation, à remettre aux administrateurs, est dans {status['secretsFile']} (bootstrap_code).")
            print("  2. Chaque administrateur crée sa clé dans le concepteur, page « Première connexion », avec ce code.")
            print("  3. L'un d'eux signe la version initiale, page « Initialisation » : l'écran affiche une empreinte.")
            print("  4. python tools/run_local.py anchor <empreinte>   puis, à l'écran : « Proposer de nouveau ».")
            if bootstrap.get("state") == "PROPOSED":
                print(f"  Une version initiale est proposée ; le serveur de workflows annonce l'empreinte {bootstrap.get('anchor')}.")
                print("  Ne l'inscrire qu'après l'avoir comparée à celle qu'affiche l'écran de l'administrateur.")
        else:
            print("La passerelle est lancée avec son ancre. À l'écran du concepteur, page « Initialisation » : « Proposer de nouveau ».")
    print()
    print(f"Sorties des processus : {status['logs']}")


def main(arguments: list | None = None) -> int:
    parser = argparse.ArgumentParser(description="Version locale du prototype flowWallet.", formatter_class=argparse.RawDescriptionHelpFormatter,
                                     epilog=__doc__)
    parser.add_argument("--var", type=Path, default=DEFAULT_VAR, help="dossier des données locales (défaut : var/ à la racine du dépôt)")
    commands = parser.add_subparsers(dest="command", required=True)

    start = commands.add_parser("start", help="démarre ce qui ne tourne pas encore")
    start.add_argument("--demo", action="store_true", help="au premier lancement : met en place le jeu de démonstration")
    start.add_argument("--no-build", action="store_true", help="ne reconstruit pas les serveurs ni les applications")
    start.add_argument("--wallets", type=int, help="nombre de postes de wallet (défaut : 1, ou 5 avec --demo)")
    start.add_argument("--designers", type=int, help="nombre de postes de concepteur (défaut : 1, ou 2 avec --demo)")
    start.add_argument("--port-offset", type=int, help="décale tous les ports ; fixé au premier lancement (sert aux tests)")

    status = commands.add_parser("status", help="dit ce qui tourne et à quelles adresses")
    status.add_argument("--json", action="store_true", help="rend l'état en JSON")
    commands.add_parser("stop", help="arrête tout ; les données restent")
    anchor = commands.add_parser("anchor", help="inscrit l'ancre de la passerelle et la lance")
    anchor.add_argument("hash", help="empreinte de la version initiale, lue à l'écran du concepteur")
    fund = commands.add_parser("fund", help="alimente une adresse en ETH de test sur le nœud local")
    fund.add_argument("address")
    fund.add_argument("eth", nargs="?", type=float, default=10.0, help="montant en ETH (défaut : 10)")
    balance = commands.add_parser("balance", help="lit le solde d'une adresse sur le nœud local")
    balance.add_argument("address")
    reset = commands.add_parser("reset", help="arrête tout et efface les données locales")
    reset.add_argument("--yes", action="store_true", help="confirme l'effacement")

    options = parser.parse_args(arguments)
    var = options.var.resolve()
    try:
        if options.command == "start":
            launcher.start(var, demo=options.demo, build=not options.no_build, offset=options.port_offset,
                           wallets=options.wallets, designers=options.designers)
            print()
            show(launcher.status(var))
        elif options.command == "status":
            current = launcher.status(var)
            print(json.dumps(current, indent=2, ensure_ascii=False)) if options.json else show(current)
        elif options.command == "stop":
            launcher.stop(var)
        elif options.command == "anchor":
            launcher.set_anchor(var, options.hash)
            print()
            show(launcher.status(var))
        elif options.command == "fund":
            print(f"Solde de {options.address.lower()} : {eth(launcher.fund_command(var, options.address, options.eth))} ETH")
        elif options.command == "balance":
            print(f"Solde de {options.address.lower()} : {eth(launcher.balance_command(var, options.address))} ETH")
        elif options.command == "reset":
            if not options.yes:
                raise LocalRunError("« reset » efface les clés des comptes, les bases, la chaîne locale et les secrets de ce dossier. "
                                    "Pour confirmer : python tools/run_local.py reset --yes")
            launcher.reset(var)
    except LocalRunError as error:
        print(f"Erreur : {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
