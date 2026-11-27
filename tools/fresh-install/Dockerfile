# Un « poste vierge » pour éprouver la procédure d'installation (docs/EXPLOITATION.md, section 1).
#
# L'image ne contient que ce qu'un administrateur installe une fois sur le poste. Tout le reste est
# fait par un utilisateur sans droits, avec tools/install.sh, exactement comme l'écrit la procédure.
# Lancement : bash tools/fresh-install/run.sh
FROM ubuntu:26.04

ENV DEBIAN_FRONTEND=noninteractive LANG=C.UTF-8

# 1. Ce que l'administrateur installe (docs/EXPLOITATION.md, « Prérequis du poste »).
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl git tar gzip python3 python3-venv libatomic1 \
 && rm -rf /var/lib/apt/lists/*

# 2. Un utilisateur ordinaire.
RUN useradd --create-home --shell /bin/bash poste
USER poste
WORKDIR /home/poste/flowWallet

# 3. Ce que l'utilisateur fait lui-même : bash tools/install.sh, dans le dépôt.
#    Seuls les fichiers que lit le script sont copiés avant lui ; le reste du dépôt arrive juste
#    après. Le résultat est celui d'un « git clone » suivi du script, mais Docker ne refait pas
#    toute l'installation (un quart d'heure de téléchargements) à chaque changement d'un autre fichier.
COPY --chown=poste:poste env.sh ./
COPY --chown=poste:poste tools/install.sh tools/requirements.txt tools/
COPY --chown=poste:poste frontend/package.json frontend/package-lock.json frontend/
RUN bash tools/install.sh
COPY --chown=poste:poste . ./

# 4. Les bibliothèques du système dont Chromium a besoin : seul geste d'administrateur après l'installation.
USER root
RUN /home/poste/flowWallet/.venv/bin/playwright install-deps chromium && rm -rf /var/lib/apt/lists/*
USER poste

# 5. La vérification : les trois suites, puis la version locale lancée en une commande.
CMD ["bash", "tools/fresh-install/check.sh"]
