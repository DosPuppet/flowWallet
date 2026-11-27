#!/usr/bin/env bash
# Éprouve la procédure d'installation sur un poste vierge, joué par un conteneur Docker.
#
# Usage, depuis la racine du dépôt :   bash tools/fresh-install/run.sh
#
# Le dépôt est copié tel que git le connaît (fichiers suivis, et nouveaux fichiers non ignorés) :
# ni constructions, ni dépendances, ni données locales. Il faut Docker et un accès à Internet ;
# compter une vingtaine de minutes et quelques gigaoctets.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
image="flowwallet-poste-vierge"
cd "$root"

git ls-files -co --exclude-standard -z | tar --null -T - -cf - \
  | docker build --progress=plain -f tools/fresh-install/Dockerfile -t "$image" -

# Chromium a besoin de plus de mémoire partagée que n'en donne Docker par défaut.
docker run --rm --shm-size=1g "$image"
