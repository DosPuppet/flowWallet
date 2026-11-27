#!/usr/bin/env bash
# Installe l'outillage du projet dans l'espace de l'utilisateur, sans droits d'administrateur.
#
# Usage, depuis la racine du dépôt :   bash tools/install.sh
#
# Ce que le script attend déjà sur le poste (voir docs/EXPLOITATION.md, section 1) :
#   git, curl, tar, Python 3.14 avec le module venv, et la bibliothèque libatomic (paquet libatomic1).
#
# Ce qu'il installe, aux emplacements que connaît env.sh :
#   ~/.local/opt/jdk-25       JDK 25 (Temurin)
#   ~/.local/opt/node         Node.js 24, seulement si celui du système manque ou ne convient pas à Angular
#   ~/.local/opt/foundry/bin  anvil, cast, forge (nœud Ethereum local)
#   ~/.local/bin/ng           Angular CLI
#   ./.venv                   outils Python de tools/requirements.txt, et Chromium pour Playwright
#   frontend/node_modules     dépendances Angular
#
# Il peut être relancé : ce qui est déjà en place n'est pas réinstallé. Maven n'est pas installé :
# le wrapper du dépôt (backend/mvnw) télécharge le sien au premier usage.
set -euo pipefail

JDK_VERSION="25.0.5.1+2"
FOUNDRY_VERSION="1.5.1"
NODE_VERSION="24.18.0"
ANGULAR_CLI_VERSION="22.3.0"

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
opt="$HOME/.local/opt"
bin="$HOME/.local/bin"

say() { printf '\n== %s\n' "$1"; }
fail() { printf 'Erreur : %s\n' "$1" >&2; exit 1; }

# fetch <adresse> <fichier> : télécharge, en reprenant là où il s'est arrêté si la liaison cale ou se coupe.
fetch() {
  local try
  for try in 1 2 3 4 5 6 7 8; do
    if curl -fL --connect-timeout 30 --speed-limit 2048 --speed-time 45 -C - -o "$2" "$1"; then
      return 0
    fi
    echo "Téléchargement interrompu ; reprise n° $try dans cinq secondes…" >&2
    sleep 5
  done
  fail "téléchargement impossible : $1"
}

say "Contrôle de ce qui doit déjà être sur le poste"
for tool in git curl tar python3; do
  command -v "$tool" >/dev/null || fail "« $tool » est introuvable : l'installer d'abord (docs/EXPLOITATION.md, section 1)."
done
python3 -c 'import venv, ensurepip' 2>/dev/null || fail "le module venv de Python manque (paquet python3-venv)."
python3 --version

case "$(uname -m)" in
  x86_64) jdk_arch="x64"; foundry_arch="amd64"; node_arch="x64" ;;
  aarch64 | arm64) jdk_arch="aarch64"; foundry_arch="arm64"; node_arch="arm64" ;;
  *) fail "architecture $(uname -m) non prévue." ;;
esac
mkdir -p "$opt" "$bin"

# Angular 22 exige Node.js 22.22.3 ou plus, 24.15 ou plus, ou 26 et au-delà.
node_fits() {
  command -v node >/dev/null && command -v npm >/dev/null && node -e '
    const [major, minor, patch] = process.versions.node.split(".").map(Number);
    const fits = (major === 22 && (minor > 22 || (minor === 22 && patch >= 3))) || (major === 24 && minor >= 15) || major >= 26;
    process.exit(fits ? 0 : 1);'
}

say "Node.js"
[ -d "$opt/node/bin" ] && export PATH="$opt/node/bin:$PATH"
if node_fits; then
  echo "en place : node $(node --version) ($(command -v node)), npm $(npm --version)"
else
  echo "Node.js absent du poste, ou trop ancien pour Angular : installation de la version $NODE_VERSION dans $opt/node"
  url="https://nodejs.org/dist/v${NODE_VERSION}/node-v${NODE_VERSION}-linux-${node_arch}.tar.gz"
  tmp="$(mktemp -d)"
  fetch "$url" "$tmp/node.tar.gz"
  rm -rf "$opt/node" && mkdir -p "$opt/node"
  tar -xzf "$tmp/node.tar.gz" -C "$opt/node" --strip-components=1
  rm -rf "$tmp"
  export PATH="$opt/node/bin:$PATH"
  node_fits || fail "le Node.js installé ne convient pas."
  echo "node $(node --version), npm $(npm --version)"
fi

say "JDK $JDK_VERSION (Temurin)"
if [ -x "$opt/jdk-25/bin/javac" ]; then
  echo "déjà en place : $opt/jdk-25"
else
  archive="OpenJDK25U-jdk_${jdk_arch}_linux_hotspot_${JDK_VERSION/+/_}.tar.gz"
  url="https://github.com/adoptium/temurin25-binaries/releases/download/jdk-${JDK_VERSION/+/%2B}/$archive"
  tmp="$(mktemp -d)"
  fetch "$url" "$tmp/jdk.tar.gz"
  mkdir -p "$opt/jdk-25"
  tar -xzf "$tmp/jdk.tar.gz" -C "$opt/jdk-25" --strip-components=1
  rm -rf "$tmp"
fi
"$opt/jdk-25/bin/java" -version 2>&1 | head -1

say "Foundry $FOUNDRY_VERSION (anvil, cast, forge)"
if [ -x "$opt/foundry/bin/anvil" ]; then
  echo "déjà en place : $opt/foundry/bin"
else
  url="https://github.com/foundry-rs/foundry/releases/download/v${FOUNDRY_VERSION}/foundry_v${FOUNDRY_VERSION}_linux_${foundry_arch}.tar.gz"
  tmp="$(mktemp -d)"
  fetch "$url" "$tmp/foundry.tar.gz"
  mkdir -p "$opt/foundry/bin"
  tar -xzf "$tmp/foundry.tar.gz" -C "$opt/foundry/bin"
  rm -rf "$tmp"
fi
"$opt/foundry/bin/anvil" --version | head -1

say "Angular CLI $ANGULAR_CLI_VERSION"
if [ -x "$bin/ng" ]; then
  echo "déjà en place : $bin/ng"
else
  npm install --global --prefix "$HOME/.local" --no-fund --no-audit "@angular/cli@$ANGULAR_CLI_VERSION"
fi

say "Outils Python (./.venv)"
[ -x "$root/.venv/bin/python" ] || python3 -m venv "$root/.venv"
"$root/.venv/bin/pip" install --quiet --disable-pip-version-check -r "$root/tools/requirements.txt"
"$root/.venv/bin/python" --version

say "Chromium pour les tests dans le navigateur"
"$root/.venv/bin/playwright" install chromium \
  || fail "Playwright n'a pas pu installer Chromium. S'il manque libatomic.so.1 : sudo apt-get install libatomic1, puis relancer ce script."

say "Dépendances Angular (frontend/node_modules)"
(cd "$root/frontend" && npm ci --no-fund --no-audit)

cat <<FIN

Installation terminée. Ensuite, depuis la racine du dépôt :

  source ./env.sh
  python tools/run_local.py start --demo      # démarre la version locale avec le jeu de démonstration

Si Chromium ne se lance pas faute de bibliothèques du système, un administrateur les installe par :
  sudo $root/.venv/bin/playwright install-deps chromium
FIN
