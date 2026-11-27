# flowWallet

Prototype de conservation d'actifs numériques : des validations en quorums ordonnés que le serveur ne peut pas fabriquer, et une signature de transaction qui n'a lieu qu'après vérification des règles.

Cinq briques :

- `wallet` — application web pour créer, valider, rejeter et envoyer une transaction ;
- `designer` — application web pour définir utilisateurs, groupes, workflows et comptes ;
- `workflow-server` — serveur qui orchestre, sans pouvoir fabriquer une validation ni faire signer ;
- `signing-gateway` — serveur qui vérifie règles et validations, seul à appeler le HSM ;
- `hsm-simulator` — serveur qui fait office de HSM.

Réseau local ou de test uniquement. Le HSM est simulé.

## État

- **Lot 0** (26/11/2026) : squelettes des cinq briques, protocole écrit, schémas, vecteurs de test, et preuves que Java, TypeScript (dans Chromium) et Python signent et vérifient les mêmes objets.
- **Lot 1** (26/11/2026) : forme des objets et règles — chaîne de configuration approuvée par quorum, règles de publication, règles d'une transaction (quorums ordonnés, personnes distinctes, configuration inchangée), avec un code de refus et un vecteur de test par règle.

- **Lot 2** (26/11/2026) : HSM simulé — créer une clé, lire une clé publique, signer un condensat ; clés chiffrées au repos, journal chaîné, jeton exigé, ni export ni import ni suppression.

- **Lot 3** (26/11/2026) : passerelle de signature — elle revérifie tout le dossier, construit la transaction, la fait signer par le HSM et la diffuse ; exécutions enregistrées étape par étape et reprises après un arrêt brutal ; base PostgreSQL embarquée.

- **Lot 4** (26/11/2026) : serveur de workflows — initialisation, enrôlement, connexion par défi signé, brouillons de configuration figés puis approuvés, transactions de la création à la confirmation, tâches, journal. Le parcours complet se joue par l'API, sur les quatre services réels.

- **Lot 5** (26/11/2026) : wallet — première connexion (clé créée dans le navigateur, export obligatoire), mes tâches, nouvelle transaction, valider, rejeter, envoyer, annuler, historique, ma clé. Chaque signature montre le texte exact qui est signé et redemande le mot de passe ; ce que rend le serveur est revérifié dans le navigateur.

- **Lot 6** (26/11/2026) : concepteur — initialisation et ancre, invitations, utilisateurs, groupes, réseaux, comptes, éditeur d'étapes, version figée puis approuvée, versions, journal. Un workflow créé et approuvé à l'écran par deux administrateurs s'applique dans le wallet de cinq utilisateurs.

- **Lot 7** (26/11/2026) : livraison locale — installation de l'outillage par un script, lancement de l'ensemble en une commande sur une chaîne locale, jeu de démonstration, scénario à suivre pas à pas.

- **Après le lot 7** (27/11/2026) : concepteur plus visuel — les workflows se composent en schéma de briques (palette de groupes à glisser, étapes déplaçables) ; à l'approbation, chaque workflow modifié se voit avant et après, ce qui change surligné.

## Où lire quoi

| Document | Contenu |
|---|---|
| [PLAN-PROTOTYPE.md](PLAN-PROTOTYPE.md) | Le plan : principes, règles, lots |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Les composants et ce que chacun contient |
| [docs/FLUX.md](docs/FLUX.md) | Workflows, flux et échanges entre composants |
| [docs/PROTOCOL.md](docs/PROTOCOL.md) | Les objets signés : format, vérification, chaînage |
| [docs/API.md](docs/API.md) | Les interfaces HTTP des serveurs |
| [docs/CODE.md](docs/CODE.md) | L'organisation du code et ses conventions |
| [docs/SECURITY.md](docs/SECURITY.md) | Le modèle de menace et les limites connues |
| [docs/EXPLOITATION.md](docs/EXPLOITATION.md) | Installer, construire, tester, lancer |
| [docs/DEMONSTRATION.md](docs/DEMONSTRATION.md) | Le scénario de démonstration, pas à pas |
| [docs/DECISIONS.md](docs/DECISIONS.md) | Versions figées, vérifications, choix et écarts |

## Essayer

```bash
bash tools/install.sh                        # une fois : outillage dans l'espace de l'utilisateur
source ./env.sh
python tools/run_local.py start --demo       # tout démarrer, avec le jeu de démonstration
python tools/run_local.py stop               # tout arrêter
```

La commande écrit les adresses des postes, les fichiers de clé à importer et leur mot de passe. Le déroulé est dans [docs/DEMONSTRATION.md](docs/DEMONSTRATION.md).

## Vérifier

```bash
source ./env.sh
(cd backend && ./mvnw verify)
(cd frontend && ng test --watch=false && ng build wallet && ng build designer)
pytest tools
```

Le détail est dans [docs/EXPLOITATION.md](docs/EXPLOITATION.md).
