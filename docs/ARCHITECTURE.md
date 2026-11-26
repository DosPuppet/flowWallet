# Architecture de l'application

État au lot 4 (26/11/2026). Ce document décrit les composants, ce que chacun contient et ce qui les sépare. Les échanges entre eux sont dans `FLUX.md`, l'organisation du code dans `CODE.md`, le format des objets signés dans `PROTOCOL.md`.

## 1. Vue d'ensemble

Le prototype doit montrer deux choses : des validations en quorums ordonnés que le serveur ne peut pas fabriquer, et une signature de transaction qui n'a lieu qu'après vérification des règles. L'architecture découle de là : celui qui orchestre n'est pas celui qui vérifie, et celui qui vérifie est le seul à pouvoir faire signer.

```mermaid
flowchart TB
    subgraph nav["Navigateurs"]
        W["Wallet (Angular)<br/>clé de l'utilisateur"]
        D["Concepteur (Angular)<br/>clé de l'administrateur"]
    end
    WS["Serveur de workflows<br/>orchestre ; sa propre base<br/>aucun accès au HSM ni à la blockchain"]
    GW["Passerelle de signature<br/>vérifie tout ; sa propre base<br/>construit, fait signer, diffuse"]
    HSM["HSM simulé<br/>crée des clés, signe un condensat<br/>ne vérifie rien, n'exporte rien"]
    ETH[("Nœud Ethereum<br/>local ou Sepolia")]

    W -->|"objets signés"| WS
    D -->|"objets signés"| WS
    WS -->|"dossier d'autorisation"| GW
    GW -->|"condensat à signer"| HSM
    GW -->|"transaction signée (JSON-RPC)"| ETH
    W -.->|"version courante, en lecture"| GW
    D -.->|"version courante, en lecture"| GW
```

Les traits pleins sont le chemin d'une transaction. Les traits pointillés sont la lecture, par les deux applications, de la version de configuration que la passerelle tient pour courante : le serveur de workflows ne peut donc pas les maintenir sur une ancienne version.

## 2. Ce que chaque composant peut et ne peut pas faire

| Composant | Détient | Peut | Ne peut pas |
|---|---|---|---|
| Wallet | La clé de l'utilisateur, chiffrée par son mot de passe | Signer une intention, une validation, un rejet, un ordre d'envoi | Construire ou signer une transaction Ethereum ; joindre le HSM ou la blockchain |
| Concepteur | La clé de l'administrateur, chiffrée de même | Signer une version de configuration, une approbation | Publier seul : il faut le quorum des administrateurs |
| Serveur de workflows | Sa base (brouillons, objets signés reçus, journal) | Enchaîner les étapes, présenter les tâches, transmettre le dossier | Fabriquer une validation (il n'a aucune clé) ; faire signer (il n'a ni jeton ni dépendance menant au HSM) |
| Passerelle de signature | Le jeton d'accès au HSM ; la chaîne de configuration vérifiée ; les exécutions | Revérifier tout le dossier, construire la transaction, la faire signer, la diffuser | Signer sans dossier complet : les contrôles sont dans le chemin, sans mode « à blanc » |
| HSM simulé | Les clés secp256k1 des comptes, chiffrées au repos | Créer une clé, rendre une clé publique, signer un condensat de 32 octets | Exporter, importer ou supprimer une clé ; juger de ce qu'il signe |

La passerelle est le composant de confiance du prototype. Les limites de ce modèle sont dans `SECURITY.md`.

## 3. Composants

### 3.1 Wallet — `frontend/projects/wallet`

Application web Angular de l'utilisateur. Servie sur `http://localhost:4200` en local.

| | |
|---|---|
| Rôle | Créer une transaction, valider, rejeter, envoyer, suivre |
| Contenu actuel | Cadre de l'application en français, page d'accueil, contrôle du navigateur (origine sécurisée, WebCrypto, IndexedDB) |
| Prévu (lot 5) | Première connexion, mes tâches, nouvelle transaction, valider, rejeter, envoyer, historique, ma clé |

### 3.2 Concepteur — `frontend/projects/designer`

Application web Angular de l'administrateur. Servie sur `http://localhost:4201` : une origine distincte de celle du wallet, donc un stockage de clé distinct.

| | |
|---|---|
| Rôle | Définir utilisateurs, groupes, workflows et comptes ; approuver les versions de configuration |
| Contenu actuel | Cadre de l'application en français, page d'accueil, contrôle du navigateur |
| Prévu (lot 6) | Initialisation, utilisateurs, groupes, éditeur d'étapes, comptes, publication, versions, journal |

### 3.3 Bibliothèque partagée — `frontend/projects/shared`

Commune aux deux applications.

| Partie | Contenu actuel |
|---|---|
| `crypto` | Base64url strict, lecture JSON stricte, enveloppe signée (lire, vérifier, signer), interface `Signer` et signature WebCrypto, fichier de clé (créer, ouvrir), contrôle du navigateur. Aucune dépendance à Angular ; `crypto.subtle` seulement |
| `protocol` | Types TypeScript des contenus signés, identifiant d'objet, encodage d'un contenu |
| `ui` | Encadré « contrôle du navigateur » |

À venir : le coffre de clés dans IndexedDB (lot 5), les composants d'affichage d'un objet signé.

### 3.4 Serveur de workflows — `backend/workflow-server`

Serveur Spring Boot. `127.0.0.1:8081`, préfixe `/api`.

| | |
|---|---|
| Rôle | API des deux applications, brouillons, enchaînement des étapes, journal |
| Contenu actuel (lot 4) | `/api/bootstrap`, `/auth`, `/invitations`, `/enrolments`, `/config`, `/config/drafts`, `/tasks`, `/transactions`, `/accounts/{adresse}/balance`, `/audit`. Interface décrite dans `API.md` |
| Initialisation | Avec un code d'initialisation ; la version initiale n'est retenue qu'une fois acceptée par la passerelle |
| Sessions | Connexion par défi signé ; la session dit qui parle, sans donner d'autorité ; rôle administrateur ou utilisateur tiré de la version courante |
| Configuration | Brouillons modifiables, puis figés (signés par leur auteur), puis approuvés ; au quorum, la version est présentée à la passerelle |
| Transactions | Applique les mêmes règles que la passerelle, objet par objet ; garde les objets signés tels que reçus ; à l'ordre d'envoi, remet le dossier complet à la passerelle et suit l'exécution |
| Base | PostgreSQL embarqué, propre au serveur : objets signés reçus, états, sessions, journal. Aucun secret de signature |
| Ce qu'il ne peut pas | Fabriquer une validation (il n'a aucune clé) ; faire signer (il ne connaît que la passerelle, qui revérifie tout) |
| Cloisonnement | La construction échoue si le module dépend, même indirectement, de `hsm-api`, de `chain-evm` ou de web3j |

### 3.5 Passerelle de signature — `backend/signing-gateway`

Serveur Spring Boot. `127.0.0.1:8082`, préfixe `/gateway/v1`.

| | |
|---|---|
| Rôle | Contrôle des règles et des validations, construction, signature, diffusion, soldes |
| Contenu actuel (lot 3) | Les contrôles 0 à 13 du plan ; `/gateway/v1/config-versions`, `/config/head`, `/keys`, `/accounts/{adresse}/balance`, `/executions`, `/journal`. Interface décrite dans `API.md` |
| Configuration | Part de l'ancre inscrite dans ses réglages ; repasse toutes les règles sur chaque version présentée et sur toute la chaîne à chaque démarrage ; contrôle que l'adresse de chaque compte est celle de sa clé dans le HSM |
| Exécution | Une par intention, enregistrée étape par étape (nonce réservé, transaction signée, diffusée, confirmée) ; une à la fois par compte ; reprise d'elle-même après un arrêt |
| Accès | Trois lectures publiques pour les applications ; jeton du serveur de workflows pour tout le reste ; elle seule détient le jeton du HSM |
| Base | PostgreSQL embarqué, propre à la passerelle : chaîne de configuration, exécutions, journal |

### 3.6 HSM simulé — `backend/hsm-simulator`

Serveur Spring Boot. `127.0.0.1:8083`, préfixe `/hsm/v1`.

| | |
|---|---|
| Rôle | Faire office de HSM |
| Contenu actuel (lot 2) | Les trois opérations : `POST /hsm/v1/keys`, `GET /hsm/v1/keys/{ref}/public`, `POST /hsm/v1/keys/{ref}/sign` ; point d'état. Interface décrite dans `API.md` |
| Accès | Jeton de service dans l'en-tête `Authorization` ; tout appel sans jeton est refusé et consigné. Seul le point d'état est ouvert |
| Clés | secp256k1, créées dans le service ; chacune chiffrée au repos en AES-256-GCM sous une clé maîtresse ; déchiffrée le temps d'une signature seulement |
| Journal | Une ligne par opération, acceptée ou refusée, écrite avant le résultat ; lignes chaînées par leur empreinte |
| Démarrage | Refusé sans les deux secrets (jeton, clé maîtresse), sur un magasin que la clé maîtresse ne déchiffre pas, ou sur un journal altéré |
| Ce qu'il n'a pas | Ni liste, ni export, ni import, ni suppression de clé ; aucune règle : il signe ce que le porteur du jeton lui présente |
| Remplacement | La passerelle l'appelle à travers l'interface `HsmClient` (`backend/hsm-api`) : un connecteur Thales Luna pourra prendre sa place |

### 3.7 Bibliothèques Java

| Module | Rôle | Contenu |
|---|---|---|
| `custody-protocol` | Enveloppe, objets, JSON strict | Lecture JSON stricte, base64url, empreintes, enveloppe (lecture et vérification ES256 par le JDK) ; depuis le lot 1, les huit types d'objets et le contrôle de leur forme. Aucune dépendance |
| `custody-rules` | Chaîne de configuration, règles de publication, workflow, vérification du dossier | Depuis le lot 1 : chaîne vérifiée depuis l'ancre, règles de publication, règles d'une transaction objet par objet et dossier complet, avancement. Pur : ni base, ni réseau, ni horloge |
| `chain-evm` | Couche Ethereum ; seul module avec web3j | Construction d'un transfert EIP-1559, condensat, assemblage d'une signature externe (forme basse de `s`, indice de récupération, contrôle de l'adresse), accès JSON-RPC |
| `hsm-api` | Contrat d'interface du HSM | Interface `HsmClient` : créer une clé, lire une clé publique, signer un condensat ; `HsmException` et ses raisons de refus |

| `service-support` | Ce que les deux serveurs ont en commun (lot 3) | Base PostgreSQL locale, lecture stricte des requêtes, traduction des refus, jetons. Rien qui touche au HSM ou à la blockchain |

### 3.8 Protocole — `protocol/`

| Dossier | Contenu |
|---|---|
| `protocol/schemas/` | Schémas JSON des objets signés, de l'enveloppe et du fichier de clé |
| `protocol/vectors/` | Vecteurs de test communs à Java, TypeScript et Python |

### 3.9 Outillage — `tools/`

Python. Ne fait partie d'aucun serveur.

| Partie | Contenu |
|---|---|
| `tools/custody` | Implémentation indépendante du protocole : lire, vérifier **et signer** une enveloppe, créer et ouvrir un fichier de clé, construire les objets |
| `tools/gen_vectors.py`, `tools/vectorgen` | Producteurs des vecteurs de test ; depuis le lot 1, ceux des règles (forme des objets, chaînes de configuration, transactions) |
| `tools/proof` | Lanceurs de l'outil Java et de la page de preuve dans Chromium |
| `tools/tests` | Vecteurs rejoués en Python et dans Chromium, schémas, preuves croisées |

À venir : jeu de démonstration, tests de bout en bout par l'API puis par le navigateur, lancement local en une commande.

## 4. Données

| Donnée | Où | Lot |
|---|---|---|
| Clé d'un utilisateur ou d'un administrateur | Navigateur (IndexedDB), chiffrée ; fichier d'export chez la personne | 5 |
| Brouillons, objets signés reçus, états des transactions, sessions, journal | Base du serveur de workflows (`var/workflow/pg`) | 4 — en place |
| Chaîne de configuration vérifiée, exécutions, journal de la passerelle | Base de la passerelle (`var/gateway/pg`), accessible à elle seule | 3 — en place |
| Clés des comptes | Magasin chiffré du HSM simulé : `var/hsm/keystore.json` | 2 — en place |
| Journal du HSM | `var/hsm/journal.jsonl` | 2 — en place |

Le HSM simulé n'a pas de base de données : deux fichiers dans son dossier, réservés à leur propriétaire, dont le format est dans `API.md` (section 1.6).

Base de la passerelle (schéma dans `signing-gateway/src/main/resources/db/migration`) :

| Table | Contenu |
|---|---|
| `config_version`, `config_approval` | La chaîne, enveloppes gardées telles que reçues |
| `execution` | Une ligne par intention exécutée : état, compte, nonce, dossier reçu |
| `execution_attempt` | Les transactions signées d'une exécution : la première, puis ses remplacements |
| `journal` | Une ligne par issue, avec son code |

Chaque service a sa base PostgreSQL. Celle de la passerelle lui est réservée : sinon le serveur de workflows pourrait effacer la trace d'une transaction exécutée et la rejouer. En local, PostgreSQL est embarqué et les données vont sous `var/` (hors git) ; voir `DECISIONS.md`, décision 3.7.

Base du serveur de workflows (schéma dans `workflow-server/src/main/resources/db/migration`) :

| Table | Contenu |
|---|---|
| `config_version`, `config_approval` | Copie de la chaîne : une version n'y entre qu'après l'accord de la passerelle |
| `bootstrap_proposal` | Version initiale proposée, tant que la passerelle ne l'a pas acceptée |
| `invitation`, `enrolment` | Invitations (empreinte du code seulement) et demandes d'enrôlement reçues |
| `auth_challenge`, `session` | Défis de connexion à usage unique ; sessions (empreinte du jeton seulement) |
| `draft`, `draft_approval` | Brouillons de configuration et leurs approbations |
| `tx`, `tx_validation`, `tx_object` | Transactions : l'intention, les validations, l'annulation, l'ordre d'envoi — tels que reçus |
| `audit` | Journal : qui a tenté quoi, avec quelle issue |

Les deux bases sont deux serveurs PostgreSQL distincts : le serveur de workflows ne peut pas lire ni modifier celle de la passerelle.

## 5. Version locale

Tout tourne sur le poste, à l'écoute de `127.0.0.1` seulement.

| Élément | Adresse | État actuel |
|---|---|---|
| Wallet | `http://localhost:4200` | Servi par `ng serve wallet` |
| Concepteur | `http://localhost:4201` | Servi par `ng serve designer` |
| Serveur de workflows | `http://127.0.0.1:8081` | Complet |
| Passerelle de signature | `http://127.0.0.1:8082` | Complète |
| HSM simulé | `http://127.0.0.1:8083` | Complet : les trois opérations, avec jeton |
| Nœud Ethereum local | `http://127.0.0.1:8545` (anvil) | Lancé par les tests de `chain-evm` sur un port libre |

`http://localhost` est traité par le navigateur comme une origine sécurisée : WebCrypto y fonctionne sans certificat (vérifié dans Chromium par `tools/tests/test_proof_browser.py`).

Ce que la version locale ne prouve pas : le cloisonnement réseau entre les serveurs, qui repose en local sur des jetons distincts, et le déploiement.

## 6. Avancement

| Lot | Contenu | État |
|---|---|---|
| 0 — Socle et preuves | Squelettes, protocole écrit, schémas, vecteurs, preuves croisées | **Fait** |
| 1 — Protocole et règles | `custody-protocol` complet, `custody-rules` | **Fait** |
| 2 — HSM simulé | Les trois opérations, clés chiffrées, journal | **Fait** |
| 3 — Passerelle | Contrôles 0 à 13, exécutions reprenables | **Fait** (essai Sepolia en attente) |
| 4 — Serveur de workflows | API, cycle de vie, journal | **Fait** |
| 5 — Wallet | Écrans de l'utilisateur | À faire |
| 6 — Concepteur | Écrans de l'administrateur | À faire |
| 7 — Livraison locale | Lancement en une commande, scénario de démonstration | À faire |
