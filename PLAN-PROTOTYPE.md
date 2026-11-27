# Plan — premier prototype « Conservation d'actifs numériques »

## Contexte

L'orientation définitive est dans `documents/Conservation - prototypage v2.pdf` : un prototype en cinq couches (interfaces, moteur de workflow, policy engine, clés et signature, connectivité blockchain), sur réseau de test, avec un HSM simulé, hébergé à terme sur un VPS Scaleway. Il doit montrer deux choses : des validations en quorums ordonnés que le serveur ne peut pas fabriquer, et une signature qui n'a lieu qu'après vérification des règles. En cas d'achat, le prototype sert de cahier des charges : le protocole doit donc être écrit, pas seulement codé.

Ce plan remplace `documents/PLAN-PROTO.md` (wallet de bureau Rust/Tauri) et reprend la pile de `documents/SYNTHESE-JAVA-ANGULAR.md`.

Décisions prises avec vous le 25/11/2026 :

- **Cinq briques** : application web wallet, application web concepteur de workflows, serveur de workflows, passerelle de signature (service séparé), serveur faisant office de HSM.
- **Pile** : Java / Spring Boot, Angular, Python pour l'outillage et les tests.
- **Post-quantique** : format prêt, classique d'abord (ECDSA P-256 aujourd'hui, seconde signature ML-DSA-65 plus tard, sans changer de format).
- **Tokenisation** : lot ultérieur ; l'architecture lui laisse sa place.
- **Réalisation** : je construis un socle exécutable ; une équipe le reprend.
- **Première version 100 % locale** : tout tourne sur le poste de développement, sans VPS. Le déploiement sur VPS devient un lot ultérieur.
- **Dépôt git** initialisé à la racine ; le dossier `documents/` en est exclu et reste local.
- **Répertoire de travail** : WSL (Ubuntu 26.04), `/home/dospu/flowWallet`.

Résultat attendu : un transfert d'ETH, créé, validé et envoyé depuis l'application web selon un workflow approuvé par les administrateurs, signé par le HSM simulé après contrôle par la passerelle. Il est diffusé sur un réseau Ethereum local, et sur Sepolia en changeant un réglage.

Le brouillon de ce plan a été relu par un agent d'architecture ; ses corrections sont intégrées ci-dessous.

## Architecture

```
 Navigateur utilisateur        Navigateur administrateur
┌──────────────────────┐      ┌──────────────────────────┐
│ Wallet (Angular)     │      │ Concepteur (Angular)     │   deux origines web distinctes
│ clé de l'utilisateur │      │ clé de l'administrateur  │
└──────────┬───────────┘      └────────────┬─────────────┘
           └────────── HTTPS (nginx) ──────┘
                           │
              ┌────────────▼─────────────┐
              │ Serveur de workflows     │  orchestre ; sa propre base ; aucun accès
              │ (Spring Boot)            │  au HSM ni au réseau blockchain
              └────────────┬─────────────┘
                           │ dossier d'autorisation
              ┌────────────▼─────────────┐
              │ Passerelle de signature  │  vérifie tout ; sa propre base ;
              │ (Spring Boot)            │  construit, fait signer, diffuse
              └──────┬───────────┬───────┘
                     │           └──────────► nœud Ethereum local, ou Sepolia (JSON-RPC)
              ┌──────▼───────────────────┐
              │ HSM simulé (Spring Boot) │  crée des clés, signe un condensat ;
              │ serveur à part           │  ne vérifie aucune règle, n'exporte rien
              └──────────────────────────┘
```

| Brique | Rôle | Ce qu'elle détient |
|---|---|---|
| `wallet` (Angular) | Créer une transaction, valider, rejeter, envoyer, suivre | Clé de l'utilisateur, chiffrée par son mot de passe, dans le navigateur |
| `designer` (Angular) | Utilisateurs, groupes, workflows (liste d'étapes + quorum), comptes ; approbation des versions de configuration | Clé de l'administrateur, idem |
| `workflow-server` (Spring Boot) | API, brouillons, enchaînement des étapes, journal | Sa base ; aucun secret de signature |
| `signing-gateway` (Spring Boot) | Contrôle des règles et des validations, construction, signature, diffusion, soldes | Jeton d'accès au HSM ; chaîne de configuration vérifiée ; exécutions |
| `hsm-simulator` (Spring Boot) | Fait office de HSM | Clés secp256k1, chiffrées au repos |
| `tools` (Python) | Jeu de démonstration, tests de bout en bout (API et navigateur), lancement local | — |

## Version de test 100 % locale

Tout tourne sur le poste, sous WSL, à l'adresse `localhost`, sans VPS et sans nom de domaine. Docker est disponible sous WSL mais n'est pas nécessaire.

| Élément | En local |
|---|---|
| Les trois serveurs Spring | Lancés avec le JDK, chacun sur son port (8081 à 8083), à l'écoute de 127.0.0.1 seulement |
| Les deux applications Angular | Servies sur deux ports (4200 et 4201), donc deux origines distinctes |
| Sécurité du navigateur | `http://localhost` est traité comme une origine sécurisée : WebCrypto fonctionne sans certificat (vérifié le 25/11/2026 avec Chromium) |
| Bases de données | PostgreSQL embarqué ou conteneur Docker, données sous `var/`, hors git. Le port 5432 du poste est déjà pris par un autre projet |
| Blockchain | Un nœud Ethereum local avec des comptes déjà alimentés : ni robinet ni Internet |
| Sepolia | Facultatif : un réglage de la passerelle ; demande Internet, pas un VPS |
| Plusieurs utilisateurs | Un profil de navigateur ou une fenêtre privée par personne ; chacun a sa propre clé |
| Jeu de démonstration | Un script crée administrateurs, utilisateurs, groupes, workflow et compte, avec des fichiers de clé à importer |

Une commande démarre l'ensemble (`python tools/run_local.py start`) et une autre l'arrête (`python tools/run_local.py stop`). L'outillage est installé (section suivante).

Ce que la version locale ne prouve pas : le cloisonnement réseau entre les serveurs (il repose sur des jetons distincts) et le déploiement par Docker Compose.

## Environnement de développement

Installé le 25/11/2026 dans l'espace de l'utilisateur, sans droits d'administrateur et sans modifier le profil du shell. Avant toute commande : `source ./env.sh`. Sur un autre poste, `bash tools/install.sh` refait cette installation (`docs/EXPLOITATION.md`, section 1).

| Outil | Version | Emplacement |
|---|---|---|
| JDK (Temurin) | 25.0.5.1 | `~/.local/opt/jdk-25` |
| Apache Maven | 3.9.16 | `~/.local/opt/maven` |
| Node.js / npm | 24.18.0 / 11.16.0 | système |
| Angular CLI | 22.3.0 | `~/.local/bin/ng` |
| Python | 3.14.4 | `./.venv` (liste dans `tools/requirements.txt`) |
| Outils de test Python | pytest 9.2.0, playwright 1.65.2, cryptography 50.0.2, eth-account 0.14.0, requests 2.34.2 | `./.venv` |
| Chromium (pour Playwright) | 159 | `~/.cache/ms-playwright` |
| Foundry : anvil, forge, cast | 1.5.1 | `~/.local/opt/foundry` |
| Docker | 29.6.1 | système |
| git | 2.53.0 | système |

Vérifié après installation : compilation Java disponible, Maven sur le JDK 25, nœud `anvil` qui répond, et dans Chromium sur `http://localhost` une signature ECDSA P-256 de 64 octets, vérifiée, avec IndexedDB disponible.

Deux manques connus : `unzip` n'est pas installé sur le système (à prendre en compte pour le wrapper Maven), et le JDK du système est un simple environnement d'exécution, d'où le JDK complet sous `~/.local/opt`.

## Principes de conception

1. **Tout objet qui fait autorité est signé dans le navigateur.** Format JWS (sérialisation JSON générale), ES256, signature sur les octets exacts du contenu : aucune canonisation entre TypeScript, Java et Python. Les objets se citent par le SHA-256 de leur contenu, jamais de leur signature.
2. **Un objet, un signataire.** Chaque contenu porte son type (`typ`, répété dans l'en-tête protégé), son signataire et un identifiant aléatoire. Un objet d'un type ne peut pas passer pour un autre, et son empreinte ne peut pas être devinée à l'avance. La liste `signatures` contient les signatures de toutes les clés du signataire : aujourd'hui une, demain deux (ECDSA + ML-DSA). Toute clé inscrite dans la configuration doit avoir signé.
3. **JSON strict partout** : clés en double, champs inconnus et nombres flottants refusés ; montants en chaînes décimales. Les objets signés sont stockés tels quels, et l'écran affiche ce qui est signé.
4. **Vérification avec les seuls moyens natifs** : le JDK en Java, `crypto.subtle` dans le navigateur. Les bibliothèques JOSE ne servent qu'à contre-vérifier dans les tests.
5. **Clé de l'utilisateur.** ECDSA P-256 générée par WebCrypto ; chiffrée en AES-256-GCM sous une clé dérivée du mot de passe (PBKDF2, 600 000 itérations ou plus) ; rangée dans IndexedDB ; export obligatoire à l'enrôlement. Le mot de passe est redemandé à chaque validation. Une interface `Signer` rend une entrée de signature complète, ce qui permettra de brancher une YubiKey (WebAuthn) ; l'enveloppe prévoit la place de ses données propres.
6. **Connexion par défi signé**, avec un objet de type « connexion » distinct des validations.
7. **Configuration chaînée et approuvée.**
   - Un document par version : administrateurs, quorum, utilisateurs et clés publiques, groupes, comptes, workflows, réseaux, plafonds de frais, durée de vie maximale d'une intention.
   - La version N+1 porte un numéro d'ordre, cite la version N et n'est valable qu'avec les approbations signées du quorum des administrateurs **de la version N**.
   - La version initiale ne contient ni compte ni workflow. Son empreinte est inscrite à la main dans la configuration de la passerelle : c'est l'ancre de confiance.
   - La passerelle rejoue toutes les règles de publication et publie en lecture seule la version qu'elle considère comme courante ; les deux applications l'affichent, ce qui empêche le serveur de la figer sur une ancienne version.
8. **Chaîne d'une transaction.** Intention signée par le créateur → validations signées, étape par étape → ordre d'envoi signé. Les validations d'une étape citent toutes le même ensemble de validations de l'étape précédente (vide à la première étape) ; l'ordre d'envoi cite la dernière étape. L'ordre est ainsi vérifiable par la passerelle.
9. **La passerelle construit la transaction** à partir de l'intention approuvée. Le navigateur et le serveur de workflows n'ont ni bibliothèque Ethereum ni accès au réseau blockchain.
10. **Le HSM simulé se comporte comme un vrai HSM** : créer une clé, lire une clé publique, signer un condensat de 32 octets. La passerelle l'appelle par une interface `HsmClient`, où un connecteur Thales Luna pourra le remplacer.
11. **Chaque service a sa base.** Celle de la passerelle (chaîne de configuration, exécutions) n'est accessible qu'à elle : sinon le serveur pourrait effacer la trace d'une transaction déjà exécutée et la rejouer.
12. **Prévu pour la suite** : type d'intention extensible, plusieurs réseaux, enveloppe à plusieurs signatures, `Signer`, `HsmClient`.

## Règles de workflow

- Un workflow : un groupe initiateur, une liste ordonnée d'étapes (groupe + nombre de validations), un groupe d'envoi. Il est attaché à un compte et à un type d'intention ; sans workflow, un compte n'émet rien.
- Le créateur ne valide pas et n'envoie pas ; une personne (et une clé) n'agit qu'une fois par transaction.
- Un rejet signé à l'étape en cours arrête la transaction.
- Une version est refusée si une étape ne peut pas être satisfaite par des personnes distinctes, si un administrateur figure dans un groupe de workflow, ou si une clé publique sert à deux personnes.
- **Transaction en cours et nouvelle configuration** : la transaction est jugée selon la version citée par l'intention ; elle n'est exécutée que si le compte, le workflow, les groupes concernés et les clés des signataires sont identiques dans la version courante. Sinon elle est refusée et doit être recréée.
- États : `Créée` → `En attente de validation (étape i/n)` → `Validée, prête à envoyer` → `Envoi en cours` → `Envoyée` → `Confirmée` ou `Échec` ; sorties : `Rejetée`, `Annulée`, `Expirée`.

## Contrôles de la passerelle, dans l'ordre

0. Appelant authentifié, tailles bornées, lecture stricte, type de chaque objet.
1. Intention déjà connue : rendre ou reprendre l'exécution enregistrée, sans rien réévaluer.
2. La version citée appartient à la chaîne enregistrée depuis l'ancre.
3. Intention : toutes les clés du signataire ont signé ; il est membre du groupe initiateur du workflow du compte ; expiration et durée de vie maximale respectées.
4. Compte actif, réseau autorisé et conforme à celui du point d'accès, montant positif, destinataire bien formé.
5. Pour chaque étape : exactement le quorum de validations, sur cette intention et cette étape, de membres du bon groupe, citant l'ensemble des validations de l'étape précédente.
6. Ordre d'envoi : cite la dernière étape, signé par un membre du groupe d'envoi, non expiré.
7. Créateur, valideurs et expéditeur tous distincts, par personne et par clé.
8. Compte, workflow, groupes et clés inchangés dans la version courante.
9. Frais et solde sous les plafonds ; au-dessus, refus avant toute réservation et l'ordre d'envoi reste réutilisable.
10. Verrou du compte, refus si une exécution est en attente, réservation du nonce, enregistrement de la transaction non signée.
11. Signature par le HSM ; `s` ramené à sa forme basse ; indice de récupération ; l'adresse retrouvée doit être celle du compte.
12. Enregistrement de la transaction signée, puis diffusion.
13. Journal : un code de refus unique par issue.

## Arborescence du dépôt

```
flowWallet/
  README.md               point d'entrée
  PLAN-PROTOTYPE.md       ce plan
  CLAUDE.md               repères pour les sessions de travail
  env.sh                  environnement de développement (à sourcer)
  .gitignore              exclut documents/, var/, les sorties de construction et les fichiers de secrets
  documents/              documents existants et PDF d'orientation ; hors git
  protocol/               schémas JSON des objets signés + vecteurs de test communs aux trois langages
  backend/                Maven multi-modules, avec wrapper
    custody-protocol/     enveloppe, objets, JSON strict
    custody-rules/        chaîne de configuration, règles de publication, workflow, vérification du dossier
    chain-evm/            construction EIP-1559, assemblage de la signature, accès RPC (seul module avec web3j)
    hsm-api/              contrat d'interface du HSM
    hsm-simulator/        /hsm/v1/keys, /keys/{ref}/public, /keys/{ref}/sign
    signing-gateway/      /gateway/v1/keys, /config-versions, /config/head, /executions, /accounts/{adresse}/balance
    workflow-server/      /api/bootstrap, /auth, /enrolments, /config/drafts, /tasks, /transactions, /audit
    service-support/      base locale, lecture stricte des requêtes, refus : commun aux deux serveurs
  frontend/               un espace de travail Angular
    projects/shared/      crypto (coffre de clés, Signer, enveloppe), protocole (types), composants communs
    projects/wallet/
    projects/designer/
    proof-harness/        page de preuve : la bibliothèque partagée exercée dans Chromium par les tests
  tools/                  Python : implémentation indépendante du protocole, vecteurs, jeu de démonstration, tests API et navigateur (Playwright), lancement local
  var/                    données locales (bases, clés du HSM simulé, journaux) ; hors git
  docs/                   PROTOCOL.md, ARCHITECTURE.md, FLUX.md, API.md, CODE.md, SECURITY.md (modèle de menace), DECISIONS.md, EXPLOITATION.md
```

- **Persistance** : PostgreSQL, une base par service, embarqué en local ou en conteneur Docker. Schémas gérés par Flyway. Le HSM simulé range ses clés dans un fichier chiffré.
- **Cloisonnement** : jetons de service distincts ; une règle de construction interdit `hsm-api` et web3j dans `workflow-server` ; les services n'écoutent que sur 127.0.0.1.
- **Réseau blockchain** : un nœud Ethereum local pour les tests automatiques et la démonstration ; Sepolia en vérification manuelle. Pas de mode « à blanc » dans le chemin de signature.

## Lots

| Lot | Contenu | Critère d'acceptation (automatique sauf mention) | Charge équipe (indicative) |
|---|---|---|---|
| **0 — Socle et preuves** | Squelettes Maven et Angular. `PROTOCOL.md`, schémas, vecteurs. Preuves : même objet signé et vérifié en TypeScript (dans Chromium), Python et Java ; fichier de clé lu des deux côtés ; transaction EIP-1559 assemblée avec une signature externe et acceptée par le nœud local | Les preuves passent ; versions figées dans `DECISIONS.md` | 20 j |
| **1 — Protocole et règles** | `custody-protocol`, `custody-rules` | Un test par règle ; chaque cas de refus rend son propre code ; vecteurs produits par un constructeur Python indépendant | 35 j |
| **2 — HSM simulé** | Les trois opérations, clés chiffrées au repos, journal | Aucune opération d'export, d'import ou de suppression ; appel sans jeton refusé | 10 j |
| **3 — Passerelle** | Les contrôles 0 à 13, `chain-evm`, exécutions reprenables, soldes ; remplacement d'une transaction bloquée en fin de lot | Un script Python monte un dossier et obtient un transfert sur le nœud local ; arrêt brutal entre enregistrement et diffusion, puis reprise ; deux envois simultanés. Sepolia : essai manuel | 35 j |
| **4 — Serveur de workflows** | Initialisation, connexion, enrôlement, brouillons figés puis approuvés, tâches, cycle de vie, journal | Parcours complet par l'API ; aucune dépendance ni jeton menant au HSM | 45 j |
| **5 — Wallet** | Première connexion, mes tâches, nouvelle transaction, valider, rejeter, envoyer, historique, ma clé | Scénario Playwright à plusieurs navigateurs isolés, sur le jeu de démonstration | 40 j |
| **6 — Concepteur** | Initialisation, utilisateurs, groupes, éditeur d'étapes, comptes, publication, versions, journal | Un workflow créé et approuvé à l'écran s'applique dans le wallet (Playwright, sept personnes) | 35 j |
| **7 — Livraison locale** | Lancement en une commande, documentation, scénario de démonstration | Sur un poste vierge : installation selon la procédure, puis scénario complet | 20 j |

Environ 240 jours de réalisation, soit 270 à 290 avec pilotage et recette : de l'ordre de quatre personnes pendant quatre mois. Ce sont mes estimations.

Lots suivants, non détaillés : déploiement sur VPS (Docker Compose, nginx, nom de domaine et certificat, cloisonnement réseau) ; tokenisation (second réseau, contrat de jeton, circuit d'émission, suivi, lien EDI) ; seconde signature post-quantique ; YubiKey et annuaire ; SoftHSM2 puis Thales Luna derrière `HsmClient` ; règles enrichies (montants, listes blanches, plafonds).

## Ce dont j'ai besoin de votre part

- **Avant le premier commit** : une adresse e-mail git, non configurée sous WSL. *Reçue le 26/11/2026 et inscrite dans la configuration du dépôt.*
- **Facultatif, lot 3** : une adresse de point d'accès Sepolia et un peu d'ETH de test, pour l'essai manuel sur le vrai réseau de test.
- Git : un commit par lot, aucun envoi vers un serveur distant tant que vous ne le demandez pas.

## Vérification

- `backend` : `mvnw verify` ; `frontend` : tests puis construction des deux applications ; `tools` : `pytest` (API, puis navigateur).
- Cas de refus à la passerelle, chacun avec son code :
  - quorum insuffisant ou dépassé ; étapes hors ordre ; même personne ou même clé deux fois ; créateur qui valide ou envoie ;
  - validation rejouée sur une autre transaction ; objet d'un type présenté pour un autre ; intention modifiée après validation ;
  - utilisateur retiré, clé changée ou groupe modifié depuis la création ;
  - version approuvée par trop peu d'administrateurs, par ceux de la mauvaise version, ou non chaînée à l'ancre ;
  - dossier fabriqué par le serveur sans signatures d'utilisateurs ;
  - intention expirée ; intention exécutée deux fois ; frais au-dessus du plafond ; second envoi pendant qu'un premier est en attente.
- Scénario de démonstration : administrateurs `alice` et `albert` ; `bruno` (groupe A), `chloé` (B), `david` et `emma` (C), `fanny` (envoi). Publier A×1 → B×1 → C×2, créer, valider à chaque étape, envoyer, constater le transfert sur le nœud local (ou sur Etherscan Sepolia) ; puis un rejet et une expiration.

## Limites connues du prototype (iront dans `docs/SECURITY.md`)

1. **Le code du wallet est servi par un serveur.** Un serveur web compromis peut livrer un code qui vole le mot de passe. La YubiKey réduit ce risque dans la cible.
2. **Le HSM est simulé** : la clé est dans un logiciel.
3. **La passerelle est un composant de confiance.**
4. **Un rejet est appliqué par le serveur** : un serveur compromis pourrait l'ignorer si le quorum est atteint par d'autres.
5. **La clé d'un utilisateur est liée à un navigateur** ; fichier d'export et mot de passe perdus, il faut un nouvel enrôlement.
6. **Jetons de service statiques** entre les serveurs ; TLS mutuel plus tard.
7. **Le cloisonnement réseau n'est pas prouvé en local** : il repose sur les jetons, jusqu'au lot de déploiement.
8. **Réseau local ou de test uniquement.**

## À vérifier au lot 0

Je ne les affirme pas sans essai. Les numéros de version viennent de la revue et sont à confirmer :

- Spring Boot 4.x avec le JDK 25 ; web3j 6.x et son JDK minimal ; Angular 22 et son lanceur de tests ;
- assemblage par web3j d'une transaction EIP-1559 avec une signature produite ailleurs (convention attendue pour l'indice de récupération) ;
- nom de l'algorithme JDK pour une signature ES256 au format brut ;
- PostgreSQL embarqué sous Linux, ou conteneur Docker sur un autre port que 5432.

Déjà vérifié à l'installation : JDK 25 complet, Angular CLI 22.3.0, nœud local `anvil`, signature ES256 brute de 64 octets depuis WebCrypto, origine `http://localhost` sécurisée.

**Fait le 26/11/2026** : les quatre points sont vérifiés ; résultats et versions retenues dans `docs/DECISIONS.md` (Spring Boot 4.2.0, web3j 6.0.0, Vitest pour Angular 22, `SHA256withECDSAinP1363Format`, PostgreSQL embarqué retenu pour la version locale).

## État au 26/11/2026

- **Lot 0 terminé.** Squelettes Maven (sept modules) et Angular (deux applications, une bibliothèque) ; `docs/PROTOCOL.md`, schémas et vecteurs ; preuves passées :
  - le même objet signé et vérifié en Java, en TypeScript dans Chromium et en Python, avec le même code de refus pour chaque objet refusé ;
  - le fichier de clé écrit par Python lu par le navigateur, et l'inverse ;
  - une transaction EIP-1559 assemblée avec une signature externe, identique à celle d'eth-account et acceptée par le nœud local.
- Versions figées, vérifications, choix et écarts : `docs/DECISIONS.md`.
- Documentation ajoutée à la demande du 26/11/2026 : `docs/ARCHITECTURE.md`, `docs/FLUX.md`, `docs/CODE.md`.
- **Lot 1 terminé.** Objets et contrôle de leur forme ; chaîne de configuration, règles de publication, règles d'une transaction et vérification du dossier dans `custody-rules`. Un vecteur au moins et un code de refus par règle (272 vecteurs, 62 codes) ; vecteurs construits par l'outillage Python, indépendant du code Java. L'annulation par le créateur est devenue un objet signé (`docs/DECISIONS.md`, lot 1).
- **Lot 2 terminé.** HSM simulé : les trois opérations à travers HTTP, clés chiffrées au repos sous une clé maîtresse, journal chaîné écrit avant chaque résultat, jeton exigé sur tout sauf le point d'état. Aucune opération d'export, d'import ou de suppression ; tout appel sans jeton est refusé et consigné (`docs/DECISIONS.md`, lot 2 ; interface dans `docs/API.md`).
- **Lot 3 terminé**, sauf l'essai manuel sur Sepolia. Passerelle : contrôles 0 à 13, exécutions reprenables après un arrêt brutal, une exécution à la fois par compte, remplacement d'une transaction bloquée, soldes. Un script Python monte un dossier et obtient un transfert sur le nœud local, à travers le HSM simulé et la passerelle lancés comme de vrais processus (`docs/DECISIONS.md`, lot 3 ; interface dans `docs/API.md`).
- **Lot 4 terminé.** Serveur de workflows : initialisation avec un code d'initialisation et l'ancre de la passerelle, enrôlement par invitation, connexion par défi signé, brouillons figés puis approuvés et publiés par la passerelle, tâches, cycle de vie complet, journal. Parcours complet par l'API sur quatre processus réels ; aucune dépendance ni jeton menant au HSM (`docs/DECISIONS.md`, lot 4 ; interface dans `docs/API.md`).
- **Lot 5 terminé.** Wallet : première connexion (clé créée et chiffrée dans le navigateur, export obligatoire, demande d'enrôlement), connexion, mes tâches, nouvelle transaction, valider, rejeter, envoyer, annuler, historique, ma clé. Le scénario de démonstration est joué dans Chromium depuis cinq navigateurs isolés, jusqu'au transfert sur le nœud local ; ce que rend le serveur de workflows est revérifié à l'écran (`docs/DECISIONS.md`, lot 5).
- **Lot 6 terminé.** Concepteur : initialisation (l'écran donne l'ancre à inscrire dans la passerelle), invitations, utilisateurs, groupes, réseaux, comptes, éditeur d'étapes, version figée puis approuvée, versions, journal. Sept personnes dans sept navigateurs isolés, en partant d'une pile vide : un workflow créé et approuvé à l'écran s'applique dans le wallet (`docs/DECISIONS.md`, lot 6).
- **Lot 7 terminé.** Livraison locale : `bash tools/install.sh` installe l'outillage dans l'espace de l'utilisateur ; `python tools/run_local.py start --demo` lance le nœud local, les trois serveurs et les postes des deux applications, avec le jeu de démonstration ; `stop` arrête tout, les données restant sous `var/`. Scénario pas à pas dans `docs/DEMONSTRATION.md` (`docs/DECISIONS.md`, lot 7). L'essai sur Sepolia vient dans un second temps.
- Dépôt git : lots 0 à 7 commités sur `main`. L'essai sur poste vierge reste à faire aboutir ; Sepolia vient dans un second temps.
