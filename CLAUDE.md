# Repères pour les sessions de travail

## Le projet

Prototype de conservation d'actifs numériques, en cinq briques :

- `wallet` : application web Angular pour créer, valider, rejeter et envoyer une transaction ;
- `designer` : application web Angular pour définir utilisateurs, groupes, workflows et comptes ;
- `workflow-server` : serveur Spring Boot qui orchestre, sans pouvoir fabriquer une validation ni faire signer ;
- `signing-gateway` : serveur Spring Boot qui vérifie règles et validations, seul à appeler le HSM ;
- `hsm-simulator` : serveur Spring Boot qui fait office de HSM.

Pile : Java / Spring Boot, Angular, Python pour l'outillage et les tests.

## Où lire quoi

1. `PLAN-PROTOTYPE.md` : le plan en vigueur (architecture, principes, contrôles de la passerelle, lots, vérification).
2. `docs/` : la documentation du code, tenue à jour à chaque lot.
   - `PROTOCOL.md` : objets signés, vérification, chaînage, codes de refus ;
   - `ARCHITECTURE.md` : composants et leur contenu ; `FLUX.md` : workflows, flux, échanges ; `CODE.md` : organisation du code et conventions ;
   - `API.md` : interfaces HTTP des serveurs ;
   - `DECISIONS.md` : versions figées, vérifications, choix, écarts ; `SECURITY.md` ; `EXPLOITATION.md` : installer, construire, tester, lancer ; `DEMONSTRATION.md` : le scénario pas à pas.
3. `documents/HISTORIQUE.md` : d'où vient le projet, décisions en vigueur, pistes abandonnées, statut de chaque document.
4. `documents/` : orientation du commanditaire (PDF), plans et synthèses antérieurs, transcription de la session d'origine dans `documents/historique/`.

Le dossier `documents/` est local : il est exclu de git et ne doit pas y être ajouté.

## État

Au 26/11/2026 :

- **Lot 0 terminé** : squelettes, protocole écrit, schémas, vecteurs, preuves croisées Java / TypeScript / Python, transaction EIP-1559 sur nœud local. Commité et envoyé sur `origin` par l'utilisateur.
- **Lot 1 terminé**, commité sur `main` (envoi sur `origin` à faire par l'utilisateur) : objets et contrôle de leur forme (`custody-protocol`, paquet `objects`), règles (`custody-rules` : `ConfigChain`, `ConfigRules`, `TransactionRules`), vecteurs de règles construits par `tools/vectorgen/`.
- **Lot 2 terminé**, commité sur `main` (envoi sur `origin` à faire par l'utilisateur) : HSM simulé complet (`hsm-simulator` : `KeyVault`, `EncryptedKeyStore`, `Journal`, `AccessTokenFilter`, `KeysController`), interface dans `docs/API.md`. Il ne démarre qu'avec `HSM_ACCESS_TOKEN` et `HSM_MASTER_KEY`.
- **Lot 3 terminé** : passerelle de signature (`signing-gateway` : `ExecutionService`, `ConfigStore`, `AccessFilter`, `GatewayController`), module `service-support`, PostgreSQL embarqué. Essai Sepolia non fait (il faut un point d'accès et de l'ETH de test).
- **Lot 4 terminé** : serveur de workflows (`workflow-server` : `Onboarding`, `Sessions`, `Drafts`, `Transactions`, `ApiController`). Le parcours complet se joue par l'API (`tools/tests/test_workflow_server.py`).
- Lots 3 et 4 commités sur `main`, un commit chacun (envoi sur `origin` à faire par l'utilisateur).
- **Lot 5 terminé** : wallet (`frontend/projects/wallet/src/app/pages`), et dans `shared` : `api` (`ApiClient`, `GatewayReader`, `ConfigService`), `session` (`IdentityService`), `ui` (`SignPanel`, `KeySetup`), `crypto/key-vault`, `protocol/verify`. Preuve : `tools/tests/test_wallet.py` (Chromium, jeu de démonstration `tools/proof/demo.py`).
- **Lot 6 terminé** : concepteur (`frontend/projects/designer/src/app/pages` : `bootstrap`, `home`, `draft`, `versions`, `journal`). Preuve : `tools/tests/test_designer.py` (sept personnes, pile vide au départ).
- Lots 5 et 6 commités sur `main`, un commit chacun (envoi sur `origin` à faire par l'utilisateur). Le commit du lot 5 porte la bibliothèque partagée, le wallet et l'outillage ; celui du lot 6 le concepteur et la documentation des deux lots. 
- **Lot 7 terminé**, commité sur `main` (envoi sur `origin` à faire par l'utilisateur) : installation par `tools/install.sh`, lancement en une commande (`tools/run_local.py`, paquet `tools/localrun`), `docs/DEMONSTRATION.md`, procédure rejouée sur un poste vierge joué par un conteneur (`tools/fresh-install`). Preuve : `tools/tests/test_run_local.py`. L'essai sur poste vierge (`bash tools/fresh-install/run.sh`) n'a pas encore abouti : à refaire. Reste, dans un second temps, à la demande de l'utilisateur : l'essai sur Sepolia.

- **Après le lot 7** (27/11/2026), commité sur `main` (envoi sur `origin` à faire par l'utilisateur) : concepteur en schéma de briques (`frontend/projects/designer/src/app/workflow/workflow-builder`), avant / après à l'approbation ; `docs/DECISIONS.md`, dernière section.

Depuis cette session, l'accès SSH à GitHub ne fonctionne pas : l'utilisateur envoie lui-même.

Vérification complète : `(cd backend && ./mvnw verify)`, `(cd frontend && ng test --watch=false && ng build wallet && ng build designer)`, `pytest tools`.

Voir le prototype tourner : `python tools/run_local.py start --demo`, puis `status`, `stop` ; données sous `var/` (hors git).

## Environnement

- Poste : WSL, Ubuntu 26.04. Pas de droits d'administrateur disponibles pour les sessions : installer dans l'espace de l'utilisateur.
- Avant toute commande : `source ./env.sh` (JDK 25, Maven, Foundry, Angular CLI, environnement Python).
- Versions installées : voir la section « Environnement de développement » du plan.
- Docker est disponible. Le port 5432 est pris par un autre projet.
- `unzip` n'est pas installé sur le système.

## Règles de travail

- Interface en français. Code et identifiants en anglais. Documents du projet en français.
- Tout code est documenté dans `docs/`, en plus des commentaires dans le code. La documentation est en markdown pour l'instant. Documentation et commentaires de code sont en français.
- La documentation couvre : les workflows, flux et échanges entre briques ; l'architecture de l'application, ses composants et leur contenu ; l'architecture du code.
- Un commit par lot, sur demande ; aucun envoi vers un serveur distant sans demande.
- Les objets signés, les règles et les contrôles de la passerelle suivent le plan ; tout écart se note dans `docs/DECISIONS.md`.
- Pas de mode « à blanc » ni de contournement dans le chemin de signature.
- Les faits non vérifiés (versions, noms d'API) se vérifient par un essai avant d'être écrits comme acquis.
- `docs/PROTOCOL.md` fait foi : tout changement du protocole passe par ce texte, puis par un vecteur dans `protocol/vectors/`, puis par le code (marche à suivre dans `docs/CODE.md`, section 8).
- L'enveloppe, le JSON strict et le fichier de clé ont trois implémentations (Java, TypeScript, Python) qui doivent passer les mêmes vecteurs. La forme des objets et les règles ne sont codées qu'en Java ; leurs vecteurs sont construits par l'outillage Python, qui ne doit contenir aucune règle.
- Les producteurs de vecteurs sont déterministes : après tout changement, `python tools/gen_vectors.py`, puis les trois suites.
- Arrêter un processus lancé pour un essai par son numéro, jamais par un motif de nom (`pkill -f`).
- Ne pas toucher à la version locale de l'utilisateur (`var/`, ports 4200 à 4208, 8081 à 8083, 8545) : pour un essai du lancement local, `python tools/run_local.py --var <dossier du scratchpad> start --port-offset <N>`, puis `stop`.
- Les schémas Mermaid se vérifient par un rendu avant d'être tenus pour bons : un point-virgule dans un message de séquence suffit à les casser.
- Les écrans ne croient pas le serveur de workflows : rien de ce qui est affiché avant une signature ne vient de lui sans avoir été relu dans le navigateur (signature, empreinte), et la configuration se lit auprès de la passerelle. Tout acte signé passe par `fw-sign-panel`. Un nouvel écran qui fait signer apporte son test « serveur malhonnête » (`page.route`).
- Les tests dans le navigateur n'ont aucun crochet dans les applications ; ils lisent des `name` et des `data-testid`. Après un changement d'écran : `npx prettier --write` sur `frontend/projects`, puis `pytest tools -k "test_wallet or test_designer"`.
- Aucun secret n'a de valeur par défaut dans le code ni dans les fichiers de réglages : un service qui en manque ne démarre pas. Les secrets des tests sont dans les sources de test et marqués comme publics.
