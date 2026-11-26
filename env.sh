# Environnement de développement du projet.
# Usage : source ./env.sh   (depuis la racine du dépôt)
#
# L'outillage est installé dans l'espace de l'utilisateur, sans droits
# d'administrateur et sans modifier le profil du shell :
#   ~/.local/opt/jdk-25    JDK 25 (Temurin)
#   ~/.local/opt/maven     Apache Maven
#   ~/.local/opt/foundry   anvil, forge, cast (nœud Ethereum local)
#   ~/.local/bin           ng (Angular CLI), mvn, anvil
#   ./.venv                outils de test Python

_root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

export JAVA_HOME="$HOME/.local/opt/jdk-25"
export MAVEN_HOME="$HOME/.local/opt/maven"
export PATH="$JAVA_HOME/bin:$MAVEN_HOME/bin:$HOME/.local/opt/foundry/bin:$HOME/.local/bin:$PATH"
export NG_CLI_ANALYTICS=false

if [ -f "$_root/.venv/bin/activate" ]; then
  # shellcheck disable=SC1091
  . "$_root/.venv/bin/activate"
fi
unset _root
