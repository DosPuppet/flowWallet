"""La version locale lancée en une commande (lot 7).

``tools/run_local.py`` est appelé comme le ferait une personne, dans un dossier de données et sur
des ports propres au test. Les processus qu'il lance lui survivent : ce sont eux que les tests
interrogent, par l'état que rend la commande, par le nœud, et par les écrans dans Chromium.

Les tests de la première partie se suivent, sur une même installation de démonstration.
"""

import json
import os
import random
import re
import signal
import socket
import subprocess
import sys
import time
from pathlib import Path
from types import SimpleNamespace

import pytest
from playwright.sync_api import expect

from browser_support import Person, create_transaction, open_task, state_of, validate
from custody import envelope, keyfile
from localrun import layout as local_layout
from proof import demo, stack
from proof.scenario import RECIPIENT, Scenario, content_hash, encoded
from proof.webapps import build_apps

ROOT = Path(__file__).resolve().parent.parent.parent
RUN_LOCAL = ROOT / "tools" / "run_local.py"
SERVICES = ("anvil", "hsm", "gateway", "workflow")


@pytest.fixture(scope="module", autouse=True)
def built():
    stack.build_services()
    build_apps()


def run(var: Path, *arguments: str, check: bool = True) -> subprocess.CompletedProcess:
    """Lance la commande, comme depuis un terminal."""
    done = subprocess.run([sys.executable, str(RUN_LOCAL), "--var", str(var), *arguments], capture_output=True, text=True, timeout=300)
    if check and done.returncode != 0:
        raise AssertionError(f"run_local {' '.join(arguments)} a échoué :\n{done.stdout}\n{done.stderr}")
    return done


def status(var: Path) -> dict:
    return json.loads(run(var, "status", "--json").stdout)


def port_free(port: int) -> bool:
    """Vrai si rien n'écoute sur ce port : on essaie de le prendre (voir ``launcher._port_taken``)."""
    with socket.socket() as probe:
        probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            probe.bind(("127.0.0.1", port))
        except OSError:
            return False
    return True


def all_ports(offset: int) -> list:
    services = [base + offset for base in (local_layout.ANVIL_PORT, local_layout.WORKFLOW_PORT, local_layout.GATEWAY_PORT, local_layout.HSM_PORT)]
    return services + [local_layout.WALLET_PORT + offset + step for step in range(10)]


def free_offset() -> int:
    """Un décalage de ports sous lequel rien n'écoute."""
    for _ in range(50):
        offset = random.randrange(10_000, 50_000, 100)
        if all(port_free(port) for port in all_ports(offset)):
            return offset
    raise AssertionError("aucune plage de ports libre")


def pid_alive(pid: int) -> bool:
    try:
        return Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()[0] != "Z"
    except OSError:
        return False


def pids(current: dict) -> dict:
    found = {name: service["pid"] for name, service in current["services"].items()}
    found.update({seat["name"]: seat["pid"] for seat in current["seats"]})
    return found


def node_balance(var: Path, address: str) -> str:
    """Le solde tel que l'écrit la commande : « 10 », « 0,25 »."""
    return re.search(r": ([0-9,]+) ETH", run(var, "balance", address).stdout).group(1)


@pytest.fixture(scope="module")
def local(tmp_path_factory, browser):
    # « browser » est demandé ici pour que tous les tests de l'installation de démonstration
    # dépendent du navigateur : pytest les garde alors dans l'ordre du fichier.
    var = tmp_path_factory.mktemp("local") / "var"
    offset = free_offset()
    w = SimpleNamespace(var=var, offset=offset, contexts=[], people={})
    try:
        w.started = run(var, "start", "--demo", "--no-build", "--port-offset", str(offset)).stdout
        yield w
    finally:
        for context in w.contexts:
            context.close()
        run(var, "stop", check=False)


# --- Démarrer avec le jeu de démonstration --------------------------------------------------------------


def test_one_command_starts_everything_with_the_demo_set(local):
    current = status(local.var)

    assert current["mode"] == "demo" and current["running"]
    assert all(current["services"][name]["running"] for name in SERVICES)
    assert [seat["app"] for seat in current["seats"]] == ["wallet"] * 5 + ["designer"] * 2
    assert all(seat["running"] for seat in current["seats"])
    assert current["head"]["seq"] == 1 and current["bootstrap"]["state"] == "INITIALIZED"
    assert current["anchor"] == current["bootstrap"]["anchor"]

    # Sept personnes, sept postes : chaque poste est une origine web, donc un rangement de clé.
    people = {person["name"]: person for person in current["demo"]["people"]}
    assert list(people) == ["alice", "albert", "bruno", "chloe", "david", "emma", "fanny"]
    assert len({person["url"] for person in people.values()}) == 7
    assert people["alice"]["url"].endswith(str(4201 + local.offset)) and people["bruno"]["url"].endswith(str(4200 + local.offset))
    # Les fichiers de clé s'ouvrent avec le mot de passe annoncé, et portent les clés que la configuration inscrit.
    for name, person in people.items():
        key = keyfile.open_keyfile(Path(person["keyFile"]).read_bytes(), current["demo"]["password"])
        assert envelope.public_entry(key) == Scenario().world.pub(name)
    # Le compte du workflow est alimenté sur le nœud local.
    assert current["demo"]["balanceWei"] == str(10 * 10**18)
    assert node_balance(local.var, current["demo"]["account"]) == "10"
    # Ce que la commande a écrit suffit pour commencer.
    for expected in (people["fanny"]["url"], current["demo"]["password"], "bruno.keyfile.json", "docs/DEMONSTRATION.md"):
        assert expected in local.started
    local.people_info, local.account = people, current["demo"]["account"]


def test_each_service_receives_only_its_own_secrets(local):
    secrets_file = local.var / "run" / "secrets.json"
    assert secrets_file.stat().st_mode & 0o777 == 0o600 and (local.var / "run").stat().st_mode & 0o777 == 0o700
    secrets = json.loads(secrets_file.read_text())
    assert len(set(secrets.values())) == 4 and all(len(value) >= 48 for value in secrets.values())

    def environment(pid: int) -> dict:
        entries = Path(f"/proc/{pid}/environ").read_bytes().decode(errors="replace").split("\0")
        return dict(entry.split("=", 1) for entry in entries if "=" in entry)

    def secret_names(env: dict) -> set:
        return {name for name in env if name.startswith(("HSM_", "GATEWAY_", "WORKFLOW_"))}

    running = pids(status(local.var))
    hsm, gateway, workflow = (environment(running[name]) for name in ("hsm", "gateway", "workflow"))
    assert secret_names(hsm) == {"HSM_ACCESS_TOKEN", "HSM_MASTER_KEY", "HSM_DATA_DIR"}
    assert secret_names(gateway) == {"GATEWAY_ANCHOR", "GATEWAY_ACCESS_TOKEN", "GATEWAY_HSM_ACCESS_TOKEN"}
    assert secret_names(workflow) == {"WORKFLOW_GATEWAY_ACCESS_TOKEN", "WORKFLOW_BOOTSTRAP_CODE"}
    # La clé maîtresse n'est connue que du HSM ; son jeton, de lui et de la passerelle ; le serveur de workflows n'a ni l'un ni l'autre.
    holders = {name: {label for label, value in secrets.items() if value in "\0".join(environment(pid).values())}
               for name, pid in running.items()}
    assert holders["hsm"] == {"hsm_access_token", "hsm_master_key"}
    assert holders["gateway"] == {"hsm_access_token", "gateway_access_token"}
    assert holders["workflow"] == {"gateway_access_token", "bootstrap_code"}
    assert all(holders[name] == set() for name in running if name not in ("hsm", "gateway", "workflow"))
    # Aucun secret ne passe par une ligne de commande, que tout le poste peut lire.
    for pid in running.values():
        command = Path(f"/proc/{pid}/cmdline").read_bytes().decode(errors="replace")
        assert not any(value in command for value in secrets.values())


def test_demo_scenario_runs_on_the_local_version(local, browser):
    """Le scénario du plan : un transfert validé étape par étape, puis un rejet et une expiration."""
    current = status(local.var)
    password = current["demo"]["password"]
    for name in ("bruno", "chloe", "david", "emma", "fanny"):
        info = local.people_info[name]
        person = Person(local, browser, name, info["url"], password)
        person.import_key(Path(info["keyFile"]))
        person.login()
        local.people[name] = person
    before = node_balance(local.var, RECIPIENT)

    intent_hash = create_transaction(local, "0,25")
    validate(local, "chloe", intent_hash, 1)
    validate(local, "david", intent_hash, 2)
    validate(local, "emma", intent_hash, 2)
    fanny = local.people["fanny"]
    page = open_task(fanny, intent_hash)
    page.get_by_role("button", name="Envoyer la transaction").click()
    fanny.sign("Signer l'ordre d'envoi")
    expect(state_of(fanny)).to_have_text("Confirmée", timeout=30_000)
    local.confirmed = intent_hash

    # Le transfert se constate sur le nœud local, par la commande.
    assert before == "10000" and node_balance(local.var, RECIPIENT) == "10000,25"
    assert node_balance(local.var, local.account).startswith("9,74")

    # Un rejet.
    rejected = create_transaction(local, "0,1")
    chloe = local.people["chloe"]
    page = open_task(chloe, rejected)
    page.locator("input[name=comment]").fill("Bénéficiaire non reconnu")
    page.get_by_role("button", name="Rejeter").click()
    chloe.sign("Signer le rejet")
    expect(state_of(chloe)).to_have_text("Rejetée")

    # Une expiration : l'écran propose une validité d'une minute ; ici une intention de trois secondes, par l'API.
    scenario = Scenario()
    api = demo.Api(f"http://127.0.0.1:{8081 + local.offset}", scenario)
    intent = scenario.intent(current["head"]["hash"], lifetime=3)
    api.call("bruno", "POST", "/api/transactions", {"intent": encoded(intent)}).raise_for_status()
    expect(local.people["bruno"].goto("/nouvelle").locator("select[name=lifetime] option").first).to_have_text("1 minute")
    time.sleep(4)
    history = local.people["bruno"].goto("/historique")
    expect(history.locator("tr", has=history.locator(f"a[href$='{content_hash(intent)}']")).get_by_test_id("state")).to_have_text("Expirée")
    assert node_balance(local.var, RECIPIENT) == "10000,25"


# --- Arrêter, reprendre ---------------------------------------------------------------------------------


def test_stop_then_start_resumes_where_it_was(local):
    before = status(local.var)
    running = pids(before)

    assert "11 processus arrêté(s)" in run(local.var, "stop").stdout
    stopped = status(local.var)
    assert not stopped["running"] and not any(pid_alive(pid) for pid in running.values())
    assert all(port_free(port) for port in all_ports(local.offset))
    # Les deux PostgreSQL embarqués se sont arrêtés avec leurs services.
    assert not (local.var / "gateway" / "pg" / "postmaster.pid").exists()
    assert not (local.var / "workflow" / "pg" / "postmaster.pid").exists()
    assert "Rien ne tournait" in run(local.var, "stop").stdout

    run(local.var, "start", "--no-build")
    after = status(local.var)
    assert after["running"] and after["mode"] == "demo"
    assert (after["anchor"], after["head"]) == (before["anchor"], before["head"])
    # La chaîne locale a gardé le transfert ; le HSM, la clé du compte ; les bases, l'historique.
    assert node_balance(local.var, RECIPIENT) == "10000,25"
    bruno = local.people["bruno"]
    bruno.login()
    history = bruno.goto("/historique")
    expect(history.locator("tr", has=history.locator(f"a[href$='{local.confirmed}']")).get_by_test_id("state")).to_have_text("Confirmée")

    # Et tout continue : un nouveau transfert part du même compte, avec le bon numéro d'ordre sur la chaîne.
    for name in ("chloe", "david", "emma", "fanny"):
        local.people[name].login()
    intent_hash = create_transaction(local, "0,5")
    validate(local, "chloe", intent_hash, 1)
    validate(local, "david", intent_hash, 2)
    validate(local, "emma", intent_hash, 2)
    fanny = local.people["fanny"]
    page = open_task(fanny, intent_hash)
    page.get_by_role("button", name="Envoyer la transaction").click()
    fanny.sign("Signer l'ordre d'envoi")
    expect(state_of(fanny)).to_have_text("Confirmée", timeout=30_000)
    assert node_balance(local.var, RECIPIENT) == "10000,75"


def test_start_only_launches_what_is_not_running(local):
    before = pids(status(local.var))

    # Tout tourne : la commande ne relance rien et ne reconstruit rien.
    assert "rien n'est reconstruit" in run(local.var, "start").stdout
    assert pids(status(local.var)) == before
    # Le nombre de postes ne se change pas en marche : les serveurs n'admettraient pas les nouveaux.
    refused = run(local.var, "start", "--no-build", "--wallets", "6", check=False)
    assert refused.returncode == 1 and "« stop » d'abord" in refused.stderr
    # La version locale tourne sur sa propre copie des constructions : les tests et les
    # reconstructions du dépôt ne lui retirent rien.
    for name, pid in before.items():
        command = Path(f"/proc/{pid}/cmdline").read_bytes().decode(errors="replace")
        assert name == "anvil" or str(local.var / "run" / "artifacts") in command

    # Le serveur de workflows est tué : la commande le relance, lui seul, et il retrouve sa base.
    os.kill(before["workflow"], signal.SIGKILL)
    deadline = time.monotonic() + 10
    while pid_alive(before["workflow"]) and time.monotonic() < deadline:
        time.sleep(0.1)
    assert not status(local.var)["services"]["workflow"]["running"]
    run(local.var, "start", "--no-build")
    after = pids(status(local.var))
    assert after["workflow"] != before["workflow"]
    assert {name: pid for name, pid in after.items() if name != "workflow"} == {name: pid for name, pid in before.items() if name != "workflow"}
    assert status(local.var)["bootstrap"]["state"] == "INITIALIZED"


def test_a_taken_port_is_reported_and_nothing_else_changes(local):
    before = pids(status(local.var))
    seat = status(local.var)["seats"][4]
    port = int(seat["url"].rsplit(":", 1)[1])
    os.kill(seat["pid"], signal.SIGTERM)
    deadline = time.monotonic() + 10
    while not port_free(port) and time.monotonic() < deadline:
        time.sleep(0.1)

    with socket.socket() as squatter:
        squatter.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        squatter.bind(("127.0.0.1", port))
        squatter.listen()
        refused = run(local.var, "start", "--no-build", check=False)
    assert refused.returncode == 1 and f"Le port {port} est déjà pris" in refused.stderr

    run(local.var, "start", "--no-build")
    after = pids(status(local.var))
    assert after[seat["name"]] != seat["pid"]
    assert all(after[name] == before[name] for name in SERVICES)


def test_reset_needs_a_confirmation_then_erases_everything(local):
    refused = run(local.var, "reset", check=False)
    assert refused.returncode == 1 and "reset --yes" in refused.stderr
    assert status(local.var)["running"]

    run(local.var, "reset", "--yes")
    assert status(local.var) == {"installed": False, "var": str(local.var)}
    assert not any((local.var / name).exists() for name in ("run", "anvil", "hsm", "gateway", "workflow", "demo"))
    assert all(port_free(port) for port in all_ports(local.offset))


# --- Mise en service à l'écran ----------------------------------------------------------------------------


def test_empty_start_waits_for_the_anchor_read_on_screen(tmp_path, browser):
    """Sans jeu de démonstration, la passerelle ne démarre qu'avec l'ancre que l'exploitant lit à l'écran."""
    var, offset = tmp_path / "var", free_offset()
    w = SimpleNamespace(contexts=[])
    try:
        started = run(var, "start", "--no-build", "--port-offset", str(offset)).stdout
        current = status(var)
        assert current["mode"] == "empty" and current["anchor"] is None
        assert not current["services"]["gateway"]["running"] and current["services"]["workflow"]["running"]
        assert [seat["app"] for seat in current["seats"]] == ["wallet", "designer"]
        assert "anchor <empreinte>" in started and "bootstrap_code" in started
        # Le jeu de démonstration ne s'ajoute pas après coup.
        assert run(var, "start", "--demo", "--no-build", check=False).returncode == 1
        code = json.loads((var / "run" / "secrets.json").read_text())["bootstrap_code"]
        designer = current["seats"][1]["url"]

        # Deux administrateurs créent leur clé dans le concepteur, chacun dans son navigateur.
        alice = Person(w, browser, "alice", designer, "Mot de passe d'alice")
        albert = Person(w, browser, "albert", designer, "Mot de passe d'albert")
        for admin in (alice, albert):
            admin.create_key(code, tmp_path / f"{admin.name}.keyfile.json")
        page = alice.goto("/initialisation")
        page.locator("input[name=code]").fill(code)
        page.get_by_role("button", name="Charger les demandes d'enrôlement").click()
        page.locator("input[name=admin-albert]").check()
        page.get_by_role("button", name="Relire avant de signer").click()
        alice.sign("Signer la version initiale")
        anchor = page.get_by_test_id("anchor").inner_text()
        assert status(var)["bootstrap"] == {"state": "PROPOSED", "anchor": anchor, "gatewayError": status(var)["bootstrap"]["gatewayError"]}

        # Une empreinte mal recopiée n'est pas une ancre ; une ancre fausse ne fait rien accepter, et se corrige.
        assert run(var, "anchor", anchor[:-1], check=False).returncode == 1
        run(var, "anchor", "0" * 64)
        assert status(var)["services"]["gateway"]["running"]
        page.get_by_role("button", name="Proposer de nouveau").click()
        expect(page.get_by_text("CFG_ANCHOR_MISMATCH")).to_be_visible()
        assert "remplacée" in run(var, "anchor", anchor).stdout
        page.get_by_role("button", name="Proposer de nouveau").click()
        expect(page.get_by_test_id("initialized")).to_be_visible()

        current = status(var)
        assert current["anchor"] == anchor and current["head"] == {"seq": 0, "hash": anchor}
        assert current["bootstrap"]["state"] == "INITIALIZED"
        alice.login()
        # Une fois la configuration en place, l'ancre ne se change plus.
        refused = run(var, "anchor", "1" * 64, check=False)
        assert refused.returncode == 1 and "ne se change plus" in refused.stderr
        assert status(var)["anchor"] == anchor

        # Alimenter une adresse sur le nœud local, pour le compte que créeront les administrateurs.
        address = "0x00000000000000000000000000000000000000aa"
        assert "2,5 ETH" in run(var, "fund", address, "2.5").stdout
        assert node_balance(var, address) == "2,5"
        assert run(var, "fund", "0x1234", check=False).returncode == 1
    finally:
        for context in w.contexts:
            context.close()
        run(var, "stop", check=False)
        assert all(port_free(port) for port in all_ports(offset))


def test_commands_explain_themselves_when_nothing_is_installed(tmp_path):
    var = tmp_path / "var"
    assert "Aucune version locale" in run(var, "status").stdout
    assert "Rien à arrêter" in run(var, "stop").stdout
    refused = run(var, "anchor", "0" * 64, check=False)
    assert refused.returncode == 1 and "« start » d'abord" in refused.stderr
    assert not var.exists()
