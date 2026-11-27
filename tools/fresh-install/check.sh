#!/usr/bin/env bash
# Ce qu'on fait sur le poste une fois l'installation terminée : les trois suites, puis la version
# locale lancée en une commande avec le jeu de démonstration. Lancé dans le conteneur par run.sh.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."
source ./env.sh

step() { printf '\n==================== %s\n' "$1"; }

step "Backend : ./mvnw verify"
(cd backend && ./mvnw -B -ntp -q verify > /tmp/mvn.log 2>&1) || { tail -60 /tmp/mvn.log; exit 1; }
python - <<'PY'
import glob, re
total = sum(int(re.search(r'<testsuite[^>]* tests="(\d+)"', open(path, encoding="utf-8").read()).group(1))
            for path in glob.glob("backend/*/target/*-reports/TEST-*.xml"))
print(f"tests Java passés : {total}")
PY

step "Frontend : tests et construction des deux applications"
(cd frontend && ng test --watch=false && ng build wallet && ng build designer) 2>&1 | grep -E "Tests |ERROR|bundle generation"

step "Outillage : pytest tools (API, navigateur, version locale)"
pytest tools -q 2>&1 | tail -5

step "Version locale : python tools/run_local.py start --demo"
python tools/run_local.py start --demo --no-build
python tools/run_local.py stop

step "Poste vierge : tout est passé"
