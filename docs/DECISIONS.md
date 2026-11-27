# Décisions et écarts

Ce fichier consigne les versions figées, ce qui a été vérifié par un essai, les choix faits en cours de réalisation et tout écart par rapport à `PLAN-PROTOTYPE.md`. Une décision ne se modifie pas : on en ajoute une nouvelle qui la remplace.

## Lot 0 — 26/11/2026

### 1. Versions figées

**Backend** (fixées dans `backend/pom.xml` ; le reste est géré par Spring Boot)

| Élément | Version | Remarque |
|---|---|---|
| JDK | 25.0.5.1 (Temurin) | `java.version` = 25 |
| Maven | 3.9.16 | Par le wrapper `backend/mvnw` (3.3.4, type `only-script`) |
| Spring Boot | 4.2.0 | Publié le 19/11/2026 ; apporte Spring Framework 7.1.0, Tomcat 11.0.27, Jackson 3.1.8, JUnit 6.1.3, AssertJ 3.27.7 |
| web3j | 6.0.0 | Voir décision 3.1 |
| BouncyCastle | 1.80 | Celle que tire web3j 6.0.0 |
| Nimbus JOSE + JWT | 10.10 | Tests de `custody-protocol` seulement |
| maven-enforcer-plugin | 3.6.3 | Géré par Spring Boot |

**Frontend** (plages dans `frontend/package.json`, versions exactes figées par `package-lock.json`)

| Élément | Version |
|---|---|
| Node.js / npm | 24.18.0 / 11.16.0 |
| Angular (core, CLI, build) | 22.3.0 |
| TypeScript | 6.0.3 |
| Vitest / jsdom | 5.1.2 / 31.0.1 |
| esbuild | 0.28.2 (version exacte, celle qu'utilise déjà `@angular/build`) |
| RxJS | 7.8.2 |

**Outillage** (`tools/requirements.txt`)

| Élément | Version |
|---|---|
| Python | 3.14.4 |
| pytest / pytest-playwright / playwright | 9.2.0 / 0.10.0 / 1.65.2 |
| Chromium (Playwright) | 159.0.8154.6 |
| cryptography | 50.0.2 |
| eth-account | 0.14.0 |
| jsonschema | 4.26.0 (ajouté au lot 0) |
| Foundry (anvil) | 1.5.1 |

### 2. Points « à vérifier au lot 0 » du plan

| Point | Résultat | Preuve |
|---|---|---|
| Spring Boot 4.x avec le JDK 25 | **Vérifié** avec 4.2.0 : les trois serveurs démarrent et répondent | `*ApplicationTest` des trois serveurs |
| web3j 6.x et son JDK minimal | **Vérifié** : web3j 6.0.0, JDK 21 au minimum, fonctionne sous JDK 25 | `Eip1559VectorsTest`, `LocalNodeTransferIT` |
| Angular 22 et son lanceur de tests | **Vérifié** : Vitest 5 avec jsdom, par le constructeur `@angular/build:unit-test` ; `ng test --watch=false` | Tests des trois projets |
| Assemblage par web3j d'une transaction EIP-1559 avec une signature produite ailleurs | **Vérifié**. Convention : `Sign.SignatureData.v` = 27 + indice de récupération ; web3j écrit l'indice (0 ou 1) dans la transaction. Le résultat est identique à l'octet près à celui d'eth-account | `Eip1559VectorsTest` (7 vecteurs), `LocalNodeTransferIT` |
| Nom de l'algorithme JDK pour ES256 au format brut | **Vérifié** : `SHA256withECDSAinP1363Format` | `EnvelopeVectorsTest` |
| PostgreSQL embarqué sous Linux, ou conteneur Docker sur un autre port | **Les deux fonctionnent** (essais hors dépôt). Embarqué : `io.zonky.test:embedded-postgres` 2.2.3, démarré sans droits d'administrateur en 1,5 s (0,2 s ensuite), données conservées entre deux lancements, PostgreSQL 14.25 par défaut. Docker : `postgres:16` publié sur `127.0.0.1:55432` | Voir décision 3.7 |
| Wrapper Maven sans `unzip` | **Vérifié** : le script `mvnw` se rabat sur l'archive `.tar.gz` quand `unzip` est absent | Construction complète par `./mvnw verify` |

### 3. Choix faits en cours de lot

**3.1 — web3j 6.0.0 plutôt que 6.1.0.** web3j 6.1.0 exige Jackson 3.2.3 ; Spring Boot 4.2.0 gère Jackson 3.1.8. Plutôt que de forcer une version de Jackson que Spring Boot n'a pas éprouvée, on prend web3j 6.0.0 (compilé contre Jackson 3.1.0). À revoir quand Spring Boot passera à Jackson 3.2. La dépendance d'exécution de web3j vers le SDK AWS KMS est exclue : la signature passe par le HSM.

**3.2 — `custody-protocol` n'a aucune dépendance en production.** La lecture JSON stricte est écrite à la main (comme en TypeScript) plutôt que confiée à Jackson : le comportement exact de l'analyseur fait partie du protocole, et les trois langages doivent s'accorder sur chaque cas. Python utilise son module standard durci, ce qui donne une troisième implémentation réellement différente.

**3.3 — Précisions apportées au protocole**, là où le plan laissait le détail ouvert (toutes dans `docs/PROTOCOL.md`) :

- identifiant de clé = SHA-256 de la clé publique brute ; clé publique = point non compressé en base64url ;
- en-tête protégé limité à `alg`, `kid`, `typ` ; membre `header` réservé pour WebAuthn ; au plus 4 signatures ; enveloppe d'au plus 1 Mio ;
- empreintes en hexadécimal ; adresses Ethereum en minuscules seulement ;
- entiers JSON limités à ±(2^53 − 1) ; profondeur d'au plus 32 ;
- ordre des contrôles de l'enveloppe et un code de refus par cause (`ENV_*`, `KEYFILE_*`) ;
- fichier de clé : PKCS#8 chiffré, champs en clair liés au chiffré, mot de passe normalisé en NFC, itérations bornées des deux côtés ;
- configuration : la version N+1 est signée par un administrateur de la version N, qui n'est compté dans le quorum que s'il signe aussi une approbation ; une référence qui ne mène nulle part fait refuser la version ;
- plafonds de frais portés par chaque réseau ; `network` répété dans l'intention.

**3.4 — Lecture du workflow de démonstration.** « A×1 → B×1 → C×2 » est compris ainsi : A est le groupe initiateur (bruno crée), les étapes de validation sont B×1 puis C×2, fanny envoie. C'est la seule lecture compatible avec la règle « le créateur ne valide pas » quand bruno est seul dans A.

**3.5 — Objet `custody.enrolment`.** Le plan cite l'enrôlement sans en fixer l'objet. Un format provisoire est défini (la clé signe sa propre demande) ; il sera revu au lot 4.

**3.6 — Identité Maven et paquets Java.** `groupId` `io.flowwallet`, version `0.1.0-SNAPSHOT`, paquets sous `io.flowwallet`. Le nom de domaine n'est pas réservé : à changer en une fois si le commanditaire en impose un autre.

**3.7 — Base de données : PostgreSQL embarqué pour la version locale.** Les deux voies marchent ; l'embarqué est retenu par défaut parce que le plan veut une version locale qui ne dépende pas de Docker, et que les données se rangent simplement sous `var/`. Le branchement (Flyway, une base par service) se fait aux lots 3 et 4. La version des binaires PostgreSQL (14 par défaut, jusqu'à 19 disponible) sera fixée à ce moment-là. Docker reste la voie du lot de déploiement.

**3.8 — Point d'état des serveurs.** Chaque serveur expose `GET <préfixe>/status` (`/api`, `/gateway/v1`, `/hsm/v1`), sans donnée métier ni secret, pour que le lancement local sache qu'il répond. Les jetons de service viendront aux lots 2 et 3 ; on décidera alors si ce point reste ouvert.

**3.9 — Page de preuve.** `frontend/proof-harness/` expose la bibliothèque TypeScript à Playwright pour l'exercer dans un vrai Chromium. Elle est construite à part (`npm run build:proof-harness`) et n'est jamais servie avec le wallet ou le concepteur. Elle appelle les mêmes fonctions que les applications : ce n'est pas un chemin de signature parallèle.

**3.10 — Contre-vérification JOSE en Java seulement.** Nimbus vérifie les vecteurs valides et refuse un contenu modifié (`JoseCrossCheckTest`). Pas de bibliothèque JOSE côté TypeScript : la preuve y est faite par les vecteurs communs.

### 4. Écarts par rapport au plan

| Écart | Raison |
|---|---|
| `docs/` contient en plus `ARCHITECTURE.md`, `FLUX.md` et `CODE.md` | Consigne du 26/11/2026 : documenter les flux, l'architecture de l'application et l'architecture du code |
| `frontend/proof-harness/`, `tools/custody/`, `tools/proof/` absents de l'arborescence du plan | Nécessaires aux preuves du lot 0 (décision 3.9 et implémentation Python indépendante) |
| Ordre des modules Maven : `hsm-api` avant `chain-evm` | Les tests de `chain-evm` jouent le HSM à travers le contrat `HsmClient` |
| `custody-rules` est vide | Conforme au plan : il est écrit au lot 1 |
| Le coffre de clés dans IndexedDB n'est pas écrit | Le lot 0 prouve le format (fichier de clé) ; le rangement dans le navigateur vient avec le wallet, au lot 5 |
| `tools/run_local.py` n'existe pas encore | Prévu par le plan pour la livraison locale ; rien à orchestrer avant les lots 2 à 4 |

### 5. Questions ouvertes

- Point d'accès Sepolia et ETH de test, pour l'essai manuel du lot 3.
- Version des binaires PostgreSQL embarqués (décision 3.7).

## Lot 1 — 26/11/2026

Aucune version n'a changé ; aucune dépendance n'a été ajoutée. `custody-rules` ne dépend que de `custody-protocol`, qui ne dépend que du JDK.

### 1. Choix faits en cours de lot

**1.1 — L'annulation est un objet signé** (`custody.cancellation`), signé par le créateur de l'intention et par lui seul. C'était la question laissée ouverte au lot 0. Raison : le principe 1 du plan veut que tout objet qui fait autorité soit signé dans le navigateur, et une annulation arrête une transaction. Comme le rejet, elle est appliquée par le serveur de workflows ; la passerelle ne la voit pas (limite 4 de `SECURITY.md`, étendue à l'annulation).

**1.2 — Les règles ne sont codées qu'en Java.** Le lot 0 a codé l'enveloppe trois fois parce que trois composants la lisent. Les règles de la section 7, elles, ne sont appliquées que par les serveurs. Le critère du plan (« vecteurs produits par un constructeur Python indépendant ») est tenu ainsi : l'outillage Python construit et signe les cas, avec un résultat attendu tiré du texte de `PROTOCOL.md` ; il ne contient aucune règle.

**1.3 — Un seul registre de codes de refus** : l'énumération `ErrorCode` de `custody-protocol` porte les codes `ENV_*`, `OBJ_*`, `CFG_*` et `TX_*`. La passerelle n'aura qu'un type de refus à journaliser.

**1.4 — Précisions apportées aux règles**, là où le plan laissait le détail ouvert (toutes dans `PROTOCOL.md`, section 7) :

- *Intention datée dans le futur* refusée au-delà de 300 secondes d'avance. Sans cette règle, la durée de vie maximale ne borne rien : il suffit de dater l'intention d'un an plus tard.
- *Listes d'empreintes triées* (`prev`, `validations`) : ordre strictement croissant exigé, pour qu'un ensemble n'ait qu'une écriture.
- *Approbations* : il en faut au moins le quorum (davantage est admis) ; une seule approbation non valable fait refuser la publication.
- *Validations d'une étape* : exactement le quorum, comme l'écrit le plan ; une de trop fait refuser le dossier.
- *Règles de publication ajoutées* : identifiants uniques, administrateurs et utilisateurs dans un même espace de noms, clé valide, quorum des administrateurs atteignable, plafonds de frais cohérents, pas deux comptes sur la même adresse ou la même clé du HSM, un seul workflow par compte et par type.
- *Workflow réalisable par des personnes distinctes* : contrôlé par une recherche d'affectation, parce que les groupes peuvent se recouvrir ; compter les membres ne suffit pas.
- *Configuration inchangée (contrôle 8)* : le réseau du compte doit garder le même identifiant de chaîne — le plan ne le citait pas, mais c'est lui qui dit sur quelle chaîne part la transaction. Les libellés ne comptent pas. Les plafonds de frais peuvent changer : ceux de la version courante s'appliquent.
- *Un administrateur n'est pas un utilisateur* : il ne crée, ne valide ni n'envoie.
- *Rejet* : mêmes règles qu'une validation (membre du groupe de l'étape en cours, n'ayant pas encore agi).

**1.5 — Deux façons d'appliquer les mêmes règles.** `verifyDossier` juge un dossier complet d'un bloc (passerelle) ; `admitIntent`, `admitValidation`, `admitCancellation` et `progress` le font objet par objet (serveur de workflows). Les deux passent par les mêmes contrôles élémentaires et rendent les mêmes codes.

**1.6 — Vecteurs reproductibles.** L'outillage Python signe de façon déterministe (RFC 6979) et les fichiers de clé des vecteurs ont un sel et un vecteur d'initialisation fixes. Régénérer redonne les mêmes fichiers à l'octet près ; un test (`test_vectors_reproducible.py`) refuse un fichier de vecteurs qui ne correspond plus à son producteur. Les fichiers de clé produits pour un usage réel gardent un aléa.

**1.7 — Clé publique canonique dans les schémas.** Le motif des schémas refuse maintenant une clé publique dont le base64url n'est pas canonique, comme le fait le lecteur Java.

### 2. Critère d'acceptation du lot

| Critère du plan | Tenu par |
|---|---|
| Un test par règle | Un vecteur au moins par règle : 86 pour la forme des objets, 62 pour la chaîne de configuration, 124 pour les transactions |
| Chaque cas de refus rend son propre code | 62 codes `OBJ_*`, `CFG_*` et `TX_*` ; `RuleCoverageTest` échoue si l'un d'eux n'est atteint par aucun test |
| Vecteurs produits par un constructeur Python indépendant | `tools/vectorgen/` (décision 1.2) |

Contrôle de sensibilité fait le 26/11/2026 : quatre règles ont été désactivées tour à tour dans le code (personnes distinctes, quorum des administrateurs, workflow réalisable, ordre des étapes) ; les vecteurs correspondants ont échoué à chaque fois, et eux seuls.

`TX_KEY_REPEATED` n'est atteignable par aucun vecteur : il faudrait une configuration que la chaîne refuse déjà. Le contrôle est gardé par prudence et éprouvé par un test direct.

### 3. Écarts par rapport au plan

| Écart | Raison |
|---|---|
| Nouvel objet `custody.cancellation` | Décision 1.1 |
| `tools/gen_vectors.py` est devenu le lanceur d'un paquet `tools/vectorgen/` | Un producteur par fichier de vecteurs |

### 4. Questions ouvertes

- Règles de la connexion et de l'enrôlement : au lot 4, avec le serveur de workflows.
- Durée de vie de l'ordre d'envoi : libre aujourd'hui.

## Lot 2 — 26/11/2026

Aucune version n'a changé ; aucune dépendance n'a été ajoutée (BouncyCastle et Jackson étaient déjà là).

### 1. Choix faits en cours de lot

**1.1 — Le point d'état reste ouvert, tout le reste exige le jeton.** C'était la question laissée par la décision 3.8 du lot 0. `GET /hsm/v1/status` ne dit rien des clés et sert au lancement local ; tout autre chemin, même inconnu, répond `401` sans jeton. Le filtre refuse par défaut : une route ajoutée plus tard sera protégée sans qu'on y pense.

**1.2 — Jeton de service statique**, dans l'en-tête `Authorization: Bearer` seulement, 32 caractères au moins, comparé en temps constant. Pas de valeur par défaut : le service ne démarre pas sans lui. Pas de Spring Security : un seul filtre, lisible d'un coup d'œil. Le TLS mutuel reste pour plus tard (limite 6).

**1.3 — Clé maîtresse de 32 octets, donnée par l'environnement.** Elle chiffre directement chaque clé privée (AES-256-GCM, vecteur d'initialisation aléatoire par clé) ; aucune dérivation n'est nécessaire puisqu'elle est déjà une clé de 256 bits tirée au hasard. La référence et la clé publique sont liées au chiffré ; une marque de contrôle fait reconnaître une mauvaise clé maîtresse même sur un magasin vide.

**1.4 — Les clés privées ne restent pas déchiffrées en mémoire** : le magasin les déchiffre à chaque signature et le tableau est effacé aussitôt. C'est plus près du comportement d'un vrai HSM et cela coûte un déchiffrement par signature.

**1.5 — Signature déterministe (RFC 6979)**, et rendue telle quelle : ni forme basse de `s`, ni indice de récupération. Le HSM simulé ne doit rien savoir d'Ethereum, pour que la passerelle soit écrite comme elle devra l'être face à un Thales Luna.

**1.6 — Journal en lignes JSON chaînées**, écrit avant le résultat de chaque opération, vérifié en entier au démarrage. Les appels refusés y figurent aussi. Sa fin n'est pas protégée (limite 11 de `SECURITY.md`).

**1.7 — Le service refuse de démarrer plutôt que de réparer.** Magasin illisible, clé maîtresse qui ne le déchiffre pas, entrée incohérente, journal dont la chaîne est rompue : arrêt, avec un message qui dit quoi. Un HSM qui recréerait un magasin vide en silence ferait perdre les comptes sans prévenir.

**1.8 — Octets en hexadécimal sur l'interface du HSM** (clé publique, condensat, signature), sans préfixe. C'est l'écriture d'usage pour ces valeurs côté Ethereum ; le base64url reste celle des objets signés du protocole.

**1.9 — Référence de clé** : `ref-` suivi de 32 chiffres hexadécimaux aléatoires. Pas `key-` : sous cette forme, une référence a l'allure d'une clé d'API Mailgun, et la protection contre les secrets de GitHub refuse l'envoi des commits qui en citent une en exemple (constaté le 27/11/2026). Une référence d'une autre forme est refusée avant même de consulter le magasin, et n'est pas recopiée au journal.

**1.10 — Pas d'opération de liste.** Le contrat a trois opérations ; les références créées sont connues de la passerelle et inscrites dans la configuration.

**1.11 — Le connecteur HTTP de la passerelle vient au lot 3.** Le lot 2 livre le serveur. Ses tests jouent déjà le contrat `HsmClient` à travers HTTP (`HttpHsmClient`, dans les sources de test), ce qui prouve que le contrat tient de bout en bout ; le connecteur de production sera écrit avec la passerelle, qui détient le jeton.

### 2. Critère d'acceptation du lot

| Critère du plan | Tenu par |
|---|---|
| Les trois opérations | `HsmApiTest` (à travers HTTP), `KeyVaultTest` ; signatures comparées à eth-account (`Secp256k1Test`) et vérifiées par eth-account sur le service lancé comme un processus (`test_hsm_simulator.py`) |
| Clés chiffrées au repos | `EncryptedKeyStoreTest` : la clé privée n'est pas lisible dans le fichier ; autre clé maîtresse, chiffré retouché, entrées échangées, clé publique remplacée : refusés |
| Journal | `JournalTest`, `KeyVaultTest` : une ligne par opération, pas de signature sans ligne, retouche détectée |
| Aucune opération d'export, d'import ou de suppression | `HsmApiTest` : le service expose exactement quatre routes (les trois opérations et le point d'état), et douze tentatives d'autres opérations avec le jeton donnent 404 ou 405 ; `KeyVaultTest` : le coffre n'a que les trois méthodes du contrat |
| Appel sans jeton refusé | `HsmApiTest` : onze chemins sans jeton, sept en-têtes faux, jeton dans l'adresse ou dans le corps ; tous donnent 401 et une ligne au journal, sans créer de clé ni signer |

84 tests Java dans `hsm-simulator`, 11 tests Python qui lancent le service.

### 3. Écarts par rapport au plan

Aucun. `docs/API.md` est ajouté pour décrire les interfaces HTTP au fur et à mesure qu'elles existent.

### 4. Questions ouvertes

- Où ranger le jeton et la clé maîtresse en local : au lot 7, avec le lancement en une commande (`var/`, hors git).
- Sauvegarde du magasin de clés et rotation des secrets : hors du prototype ; à traiter avec le HSM cible.

## Lot 3 — 26/11/2026

### 1. Versions

| Élément | Version | Remarque |
|---|---|---|
| PostgreSQL embarqué (`io.zonky.test:embedded-postgres`) | 2.2.3 | Lance un vrai PostgreSQL depuis le service, sans installation ni Docker |
| Binaires PostgreSQL | 17.12.0 | Fixés par `embedded-postgres-binaries-bom` ; c'était la question laissée par la décision 3.7 du lot 0 |
| Flyway, pilote PostgreSQL, HikariCP | 12.11.0, 42.7.14, 7.1.0 | Gérés par Spring Boot 4.2.0 |

Accès aux données par `JdbcClient` et SQL écrit à la main : pas d'ORM.

### 2. Choix faits en cours de lot

**2.1 — Un module `service-support`** porte ce que la passerelle et le serveur de workflows ont en commun : base locale, lecture stricte des requêtes, traduction des refus, jetons. Il ne contient rien qui touche au HSM ou à la blockchain, et le serveur de workflows peut donc en dépendre.

**2.2 — Chaque service lance son propre PostgreSQL embarqué**, dont les données restent dans son dossier (`var/gateway/pg`). La base de la passerelle est ainsi un autre serveur PostgreSQL que celle du serveur de workflows. Si le service est tué brutalement, son PostgreSQL lui survit ; au lancement suivant, le service le retrouve par `postmaster.pid`, vérifie qu'il s'agit bien d'un PostgreSQL et l'arrête avant de démarrer le sien. Sans le réglage `flowwallet.database.data-dir`, le service utilise la source de données Spring habituelle : ce sera le cas au déploiement.

**2.3 — Les requêtes sont lues en JSON strict, à la main** (`StrictBody`), pas par le convertisseur automatique de Spring : elles portent des enveloppes signées, et la lecture doit être celle du protocole. Les enveloppes y voyagent en base64url de leurs octets.

**2.4 — Trois lectures publiques** : point d'état, version courante, chaîne entière. Le plan veut que les deux applications lisent la version courante auprès de la passerelle elle-même. Tout le reste exige le jeton du serveur de workflows.

**2.5 — La passerelle contrôle que l'adresse d'un compte est celle de sa clé dans le HSM**, à la publication de chaque version. Le plan ne le citait pas. Sans ce contrôle, une version approuvée pourrait donner à un compte une adresse que le HSM ne sait pas signer, ou l'adresse d'une clé tenue ailleurs ; les fonds versés sur ce compte échapperaient au dispositif.

**2.6 — États d'une exécution** : `RESERVED` → `SIGNED` → `BROADCAST` → `CONFIRMED` ou `FAILED` ; `ABORTED` si elle n'atteint pas la chaîne. Chaque étape est enregistrée avant la suivante ; une même fonction (`advance`) sert à la première exécution et à la reprise.

**2.7 — Reprise sans crochet de test.** La reprise après un arrêt brutal entre l'enregistrement et la diffusion est prouvée de l'extérieur : un relais JSON-RPC, placé par le test entre la passerelle et le nœud, retient la requête de diffusion ; le test tue alors la passerelle (`SIGKILL`), la relance sur la même base, et constate un seul transfert. Le code de production ne contient aucun point d'arrêt.

**2.8 — Le HSM signe de façon déterministe**, donc la reprise d'une exécution `RESERVED` refait signer le même condensat et obtient la même signature : jamais deux transactions différentes pour un même nonce.

**2.9 — Une intention abandonnée est morte.** Une exécution `ABORTED` reste enregistrée : représenter le dossier la rend telle quelle. L'utilisateur recrée une intention. En revanche un refus *avant* réservation (frais, solde, compte occupé) n'enregistre rien : le même dossier reste présentable.

**2.10 — Frais** : pourboire = le réglage `gateway.priority-fee-wei`, borné par le plafond de la configuration ; prix maximal = deux fois les frais de base du dernier bloc, plus le pourboire. Au-dessus du plafond de la version **courante** : `GW_FEE_ABOVE_CAP`.

**2.11 — Remplacement** d'une transaction bloquée : même nonce, mêmes destinataire et montant, frais relevés d'un huitième au moins (ce qu'exige le réseau), toujours sous les plafonds. Il ne demande aucune nouvelle autorisation, puisqu'il exécute la même intention. Il est déclenché par le porteur du jeton (le serveur de workflows).

**2.12 — Une exécution à la fois par compte**, sous un verrou PostgreSQL (`pg_advisory_xact_lock`) : le nonce est lu au nœud et réservé dans la même transaction de base de données.

**2.13 — Les vecteurs de transaction partagent une même ancre**, et leurs comptes ont l'adresse de clés de test connues (`keys.json`, « accounts »). La passerelle peut ainsi rejouer, à travers son interface HTTP, tous les dossiers des vecteurs du lot 1.

**2.14 — Le connecteur HTTP du HSM** (`HttpHsmClient`) est dans la passerelle : c'est le seul code de production qui détient le jeton du HSM.

### 3. Critère d'acceptation du lot

| Critère du plan | Tenu par |
|---|---|
| Les contrôles 0 à 13 | `GatewayIT` : les 68 dossiers des vecteurs rejoués à travers HTTP sur 14 chaînes (contrôles 2 à 8), et un test par contrôle propre à la passerelle (0, 1, 9, 10, 11, 12, 13) |
| Un script Python monte un dossier et obtient un transfert sur le nœud local | `tools/tests/test_gateway.py` : nœud anvil, HSM simulé et passerelle lancés comme de vrais processus |
| Arrêt brutal entre enregistrement et diffusion, puis reprise | Même fichier (décision 2.7) : un seul transfert, un seul nonce, un seul condensat signé |
| Deux envois simultanés | Même fichier : deux dossiers différents du même compte (un passe, l'autre reçoit `GW_EXECUTION_PENDING` puis passe) ; le même dossier quatre fois en même temps (un seul transfert) |
| Remplacement d'une transaction bloquée | `GatewayIT` : minage coupé, remplacement, une seule des deux transactions minée ; plafonds respectés |
| Soldes | `GatewayIT` |
| Sepolia : essai manuel | **Non fait** : il demande un point d'accès et de l'ETH de test (voir « Ce dont j'ai besoin de votre part » dans le plan). La marche à suivre est dans `EXPLOITATION.md` |

### 4. Écarts par rapport au plan

| Écart | Raison |
|---|---|
| Module `service-support`, absent de l'arborescence du plan | Décision 2.1 |
| `GET /gateway/v1/journal` et `POST /gateway/v1/executions/{empreinte}/replacement`, absents de la liste du plan | Lecture du journal (contrôle 13) et remplacement d'une transaction bloquée |
| Contrôle de l'adresse des comptes à la publication | Décision 2.5 |

### 5. Questions ouvertes

- Essai sur Sepolia : en attente d'un point d'accès et d'ETH de test.
- Nombre de confirmations : une exécution est `CONFIRMED` dès le premier bloc. Suffisant sur le nœud local ; à régler pour un réseau public (réorganisations).
- La base locale PostgreSQL accepte toute connexion venue du poste : en local, « accessible à elle seule » repose sur le fait que seul le service connaît son port et son dossier (limite 7).

## Lot 4 — 26/11/2026

Aucune version n'a changé ; aucune dépendance n'a été ajoutée.

### 1. Choix faits en cours de lot

**1.1 — Initialisation en deux secrets d'exploitation.** Le plan cite l'initialisation sans la décrire. Retenu : un *code d'initialisation* (réglage du serveur de workflows) autorise à proposer la version initiale tant qu'aucune configuration n'existe ; l'*ancre* (réglage de la passerelle) dit laquelle est la bonne. Le serveur n'est initialisé que lorsque la passerelle a accepté la version. L'empreinte passe de l'administrateur à l'exploitant par un canal que le serveur ne contrôle pas.

**1.2 — Enrôlement par invitation.** Un administrateur crée une invitation pour une personne ; elle dépose sa clé avec le code, dans un objet signé par cette clé. Le format `custody.enrolment`, provisoire depuis le lot 0, est confirmé tel quel : `invitation` porte le code. Avant l'initialisation, le code est le code d'initialisation. Une demande n'inscrit rien.

**1.3 — Connexion par défi signé, session au porteur.** Le serveur rend un défi à usage unique ; la réponse `custody.login` porte le défi et l'adresse du serveur (`aud`). La session est un jeton aléatoire, gardé sous forme d'empreinte. Elle ne donne aucune autorité : le serveur exige que chaque objet présenté soit signé par la personne connectée (`API_SIGNER_MISMATCH`).

**1.4 — Deux rôles, tirés de la version courante** : administrateur (configuration) ou utilisateur (transactions). Une personne retirée de la configuration perd sa session à la requête suivante.

**1.5 — Un brouillon est un document libre ; ce qui compte est la version signée.** Le contenu d'un brouillon n'a aucune valeur et n'est pas comparé à la version que l'auteur signe en le figeant. C'est la version signée qui est jugée, approuvée et publiée.

**1.6 — Publication automatique au quorum.** La dernière approbation nécessaire déclenche la présentation à la passerelle. Si elle refuse, le brouillon reste figé avec le code du refus et peut être représenté. Une version n'entre dans la chaîne du serveur qu'après l'accord de la passerelle : la chaîne du serveur n'est jamais en avance sur celle qui fait foi.

**1.7 — Les autres brouillons figés deviennent obsolètes** quand une version est publiée : ils citaient l'ancienne version courante.

**1.8 — Le serveur applique les règles avant la passerelle**, avec le même code (`custody-rules`). À l'ordre d'envoi, il vérifie lui-même le dossier complet, puis le remet à la passerelle, qui le revérifie. Un refus passager de la passerelle (compte occupé, frais, solde, panne) laisse la transaction prête à envoyer ; seuls un changement de configuration et l'expiration la ferment.

**1.9 — Refus de la passerelle relayés tels quels** : même statut HTTP, même code. Les applications n'ont qu'un vocabulaire de refus à connaître.

**1.10 — État « Échec » élargi.** Le plan le réserve à la transaction minée en échec. Il couvre aussi les refus définitifs : configuration changée depuis la création, exécution abandonnée par la passerelle. `failureCode` dit lequel.

**1.11 — Exclusion par verrou en mémoire.** Les opérations qui changent un brouillon ou une transaction s'excluent par des méthodes `synchronized` : le serveur tourne en un seul exemplaire (limite 17).

**1.12 — Tout le monde voit tout.** Toute personne connectée lit toutes les transactions et le journal (limite 18). Les tâches, elles, sont calculées pour chacun.

**1.13 — Le serveur ne se resynchronise pas sur la passerelle.** S'il perd sa base, il ne relit pas la chaîne auprès d'elle. Le cas courant est couvert : une publication interrompue entre la passerelle et le serveur se rejoue sans dommage, la passerelle acceptant de revoir une version qu'elle connaît.

### 2. Critère d'acceptation du lot

| Critère du plan | Tenu par |
|---|---|
| Parcours complet par l'API | `tools/tests/test_workflow_server.py`, sur quatre processus réels (nœud, HSM simulé, passerelle, serveur de workflows) : initialisation, enrôlement de sept personnes, brouillon figé puis approuvé par le quorum et publié par la passerelle, connexion de chacun, transaction créée, validée étape par étape, envoyée, confirmée sur le nœud ; puis rejet, annulation, expiration, rôles, origines web |
| Initialisation, connexion, enrôlement, brouillons, tâches, cycle de vie, journal | Même fichier, et `WorkflowApiTest` (Java) pour ce que la vraie passerelle ne permet pas de provoquer à volonté : refus passagers, exécution abandonnée, configuration changée en cours de route, publication refusée puis représentée |
| Aucune dépendance ni jeton menant au HSM | Règle enforcer du module (ni `hsm-api`, ni `chain-evm`, ni web3j, même par transitivité) ; le serveur n'a aucun réglage menant au HSM ; son jeton, présenté au HSM, est refusé (`test_workflow_server_has_no_path_to_the_hsm`) |

### 3. Écarts par rapport au plan

| Écart | Raison |
|---|---|
| `/api/invitations`, `/api/config`, `/api/config/keys`, `/api/accounts/{adresse}/balance`, absents de la liste du plan | Enrôlement par invitation (1.2) ; lecture de la chaîne ; création d'une clé de compte et lecture de solde, relayées à la passerelle |
| État « Échec » élargi | Décision 1.10 |

### 4. Questions ouvertes

- Affichage de ce qui est signé et contrôle de la chaîne par les applications : lots 5 et 6.
- Où ranger, en local, les secrets des trois serveurs : lot 7, avec le lancement en une commande.
- Durée d'une session (huit heures) et d'un défi (une minute) : valeurs de départ.

## Lot 5 — 26/11/2026

Aucune version n'a changé ; aucune dépendance n'a été ajoutée. Les écrans sont faits avec Angular seul, sans bibliothèque de composants, sur une feuille de style commune.

### 1. Choix faits en cours de lot

**1.1 — Les adresses des serveurs sont lues au lancement** dans `config.json`, servi à côté de l'application, et non inscrites dans le code. La même construction sert en local, dans les tests (où les ports sont libres) et au déploiement. `apiUrl` doit être l'adresse que le serveur de workflows tient pour la sienne (`workflow.public-url`) : c'est le destinataire d'une connexion, et le wallet refuse de signer une connexion destinée à une autre adresse.

**1.2 — Le navigateur garde le fichier de clé, pas la clé.** IndexedDB (base `flowwallet`) contient l'identifiant de la personne et le texte du fichier de clé chiffré du protocole, tel qu'il est exporté. Une identité par application et par navigateur. La clé n'est jamais gardée déverrouillée : chaque signature, connexion comprise, redemande le mot de passe, ouvre le fichier, signe et oublie. Le coût est une dérivation PBKDF2 par signature (une fraction de seconde).

**1.3 — L'export précède le rangement.** À la première connexion, la clé créée n'est rangée dans le navigateur, et la demande d'enrôlement n'est envoyée, qu'après le téléchargement du fichier de clé : le bouton de suite est inactif jusque-là. Si la demande échoue (code faux), la clé reste rangée et l'écran propose de redéposer la demande.

**1.4 — Session dans l'onglet.** Le jeton de session vit dans `sessionStorage` : fermer l'onglet déconnecte. Rien d'autre n'y est écrit par le wallet, et rien dans `localStorage`.

**1.5 — Un seul composant fait signer** (`fw-sign-panel`). Il reçoit un contenu, affiche un résumé puis le texte exact, demande le mot de passe, signe ces octets. Aucune page ne signe autrement.

**1.6 — L'écran ne croit pas le serveur de workflows.** La version de configuration est lue auprès de la passerelle et son empreinte recalculée. Une transaction est décrite d'après son intention signée, dont l'empreinte doit être celle de l'adresse de la page et dont la signature est vérifiée avec les clés de la version qu'elle cite ; sans cela, aucune action n'est proposée. Le résumé du serveur ne sert qu'à l'état et aux listes. Ce point n'était pas tenu dans le premier jet des écrans (le montant affiché venait du résumé) : il a été corrigé avant la fin du lot et il est prouvé en réécrivant les réponses du serveur (`test_a_lying_server_cannot_change_what_the_validator_sees_and_signs`).

**1.7 — Chaque application n'ouvre qu'à son rôle.** Un administrateur qui se connecte au wallet est déconnecté aussitôt, avec un message. C'est un aiguillage, pas une protection : le serveur refuse de toute façon (`API_FORBIDDEN`).

**1.8 — Relecture périodique, pas de canal poussé.** Tâches, transaction ouverte : toutes les deux secondes ; version courante : toutes les cinq. La relecture d'une transaction s'arrête tant qu'une signature est proposée. Suffisant pour un prototype local ; un canal poussé (SSE) se poserait au déploiement.

**1.9 — Montants.** Saisis en ETH (virgule ou point), signés en wei, en entiers (`BigInt`) de bout en bout. L'adresse du destinataire est signée en minuscules, forme qu'exige le protocole ; la somme de contrôle EIP-55 d'une adresse saisie n'est pas vérifiée (question ouverte).

**1.10 — Durée de validité au choix** (1 h, 4 h, 24 h), bornée par celle de la configuration. L'ordre d'envoi vaut dix minutes.

**1.11 — Un refus s'affiche avec son code.** Les codes connus ont un libellé français, toujours suivi du code ; les autres s'affichent tels quels.

**1.12 — Tests dans le navigateur sur les applications construites.** `ng build`, puis un petit serveur de fichiers Python par application, chacune sur son origine, avec un `config.json` qui désigne les serveurs du test. Une personne est un contexte de navigateur isolé (stockage et session propres) dans un même Chromium. Aucun crochet de test dans les applications.

**1.13 — Jeu de démonstration par l'API** (`tools/proof/demo.py`) : il met la pile dans l'état du scénario du plan avec les clés de test, et écrit les fichiers de clé que les personnages importent à l'écran.

### 2. Critère d'acceptation du lot

| Critère du plan | Tenu par |
|---|---|
| Scénario Playwright à plusieurs navigateurs isolés, sur le jeu de démonstration | `tools/tests/test_wallet.py` : cinq personnes, cinq contextes isolés, sur quatre processus réels ; bruno crée, chloe valide, david et emma valident, fanny envoie ; le solde du destinataire augmente sur le nœud ; ce qui a été signé est ce qui était affiché (même empreinte) |
| Première connexion | Clé créée à l'écran, export exigé, fichier relu en Python avec le mot de passe, demande d'enrôlement reçue ; connexion refusée tant que la clé n'est pas inscrite |
| Mes tâches, valider, rejeter, envoyer, historique | Même fichier : tâches par personne, rejet avec commentaire, annulation par le créateur, expiration, historique |
| Ma clé | Chaque navigateur garde sa clé ; IndexedDB ne contient que le fichier chiffré ; mot de passe faux : rien n'est signé |
| (ajouté) Le serveur n'est pas cru sur parole | Résumé maquillé, intention substituée, signature empruntée : l'écran affiche le vrai contenu ou ne propose rien |

Dix tests dans Chromium ; s'y ajoutent les tests unitaires des montants, de la vérification des objets reçus et des libellés.

### 3. Écarts par rapport au plan

| Écart | Raison |
|---|---|
| « Navigateurs isolés » : des contextes isolés d'un même Chromium, pas des processus distincts | Un contexte a son stockage, ses sessions et son IndexedDB propres : c'est l'isolement d'un profil. Lancer cinq Chromium n'apporterait rien de plus à la preuve |
| Page « Transaction » et action « Annuler », absentes de la liste du plan | Le détail d'une transaction porte valider, rejeter, envoyer ; l'annulation est un objet signé depuis le lot 1 |
| Solde du compte affiché à la création | Indication utile avant de signer ; donnée par le serveur, rien n'en dépend |

### 4. Questions ouvertes

- Politique de sécurité du contenu (CSP) des deux applications : à poser avec la livraison (limite 25).
- Vérifier la somme de contrôle EIP-55 d'une adresse saisie en casse mixte.
- Contrôle de l'état d'une transaction auprès de la passerelle ou du réseau, plutôt que sur la parole du serveur (limite 22).
- Robustesse du mot de passe (limite 24).

## Lot 6 — 26/11/2026

Aucune version n'a changé ; aucune dépendance n'a été ajoutée. Aucune interface des serveurs n'a changé.

### 1. Choix faits en cours de lot

**1.1 — Initialisation à l'écran, en deux temps.** L'administrateur signe la version initiale ; tant que la passerelle ne la tient pas pour son ancre, l'écran affiche l'empreinte à lui inscrire et un bouton « Proposer de nouveau ». La version signée et le code d'initialisation sont gardés dans l'onglet (`sessionStorage`) jusqu'à l'accord de la passerelle, pour ne pas resigner — ce qui changerait l'empreinte, donc l'ancre.

**1.2 — Avant l'initialisation, on s'enrôle avec le code d'initialisation**, à la même page « Première connexion » que plus tard avec un code d'invitation. Un code d'initialisation faux est refusé par le serveur comme un accès sans session (`401`) ; à cette page, l'écran le dit en clair.

**1.3 — Un brouillon est une copie de travail de la version courante**, sans son en-tête. Le numéro d'ordre et l'empreinte de la version précédente sont fixés au moment de figer, d'après la passerelle : un brouillon resté ouvert pendant qu'une autre version est publiée se fige sur la bonne version précédente. Rappel de la décision 1.5 du lot 4 : le contenu du brouillon n'a aucune valeur, seule compte la version signée.

**1.4 — Éditeur d'étapes.** Un workflow est une liste ordonnée d'étapes (groupe, quorum) entre un groupe initiateur et un groupe d'envoi ; on ajoute, retire, monte et descend une étape. L'écran l'écrit sur une ligne, comme le plan : `grp-a×1 → grp-b×1 → grp-c×2 → grp-send`. Un seul type d'intention existe (`eth.transfer`). L'éditeur ne juge pas : c'est le serveur, avec `custody-rules`, qui refuse à l'instant de figer, et l'écran affiche le code.

**1.5 — Créer un compte crée sa clé.** « Créer le compte » demande une clé neuve au HSM, par le serveur et la passerelle, et inscrit l'adresse rendue ; l'adresse ne se saisit pas. Une clé créée pour un brouillon abandonné reste inutilisée dans le HSM (limite 16).

**1.6 — Réseaux.** Un bouton ajoute le réseau local (anvil, chaîne 31337, plafonds du jeu de démonstration) ; un formulaire déclare tout autre réseau, pour l'essai sur Sepolia. Le point d'accès du réseau, lui, est un réglage de la passerelle.

**1.7 — L'écran d'approbation dit ce qui change.** Il lit auprès de la passerelle la version que suit la version figée, vérifie avec ses clés la signature de l'auteur (qui doit en être administrateur : c'est la règle de la passerelle), et liste les différences — personnes, clés (par identifiant de clé), quorum, groupes, réseaux, comptes, workflows. L'approbation signe l'empreinte calculée par le navigateur. Ajouté en cours de lot : sans cette liste, une clé remplacée se perdait dans la description d'une version entière.

**1.8 — Les demandes d'enrôlement sont relues dans le navigateur.** Personne, clés et identifiants de clé sont tirés de la demande signée, vérifiée contre la clé qu'elle présente ; les champs de confort que rend le serveur sont ignorés. Comme le point 1.6 du lot 5, ce n'était pas tenu dans le premier jet (l'identifiant de clé affiché était celui que calculait le serveur) ; corrigé et prouvé de la même façon.

**1.9 — Une clé par personne à l'écran** (limite 27) : le protocole en admet plusieurs, les écrans n'en créent et n'en inscrivent qu'une.

**1.10 — « Versions » lit la passerelle, « Journal » lit le serveur de workflows.** La chaîne affichée est celle qui fait foi. Le journal est celui du serveur ; ceux de la passerelle et du HSM restent des fichiers et des tables d'exploitation.

**1.11 — Rôle d'une personne inscrite depuis une demande** : l'administrateur choisit, à l'inscription, utilisateur ou administrateur.

### 2. Critère d'acceptation du lot

| Critère du plan | Tenu par |
|---|---|
| Un workflow créé et approuvé à l'écran s'applique dans le wallet (Playwright, sept personnes) | `tools/tests/test_designer.py`, en partant d'une pile vide et sans rien préparer par l'API : alice et albert créent leur clé dans le concepteur ; alice signe la version initiale, dont l'empreinte lue à l'écran devient l'ancre de la passerelle, lancée à ce moment-là ; elle invite bruno, chloe, david, emma et fanny, qui créent leur clé dans le wallet ; elle les inscrit, compose groupes, réseau, compte et workflow dans l'éditeur, fige ; albert et elle approuvent ; les cinq utilisateurs déroulent une transaction jusqu'au transfert sur le nœud |
| Initialisation, utilisateurs, groupes, éditeur d'étapes, comptes, publication | Même test ; les étapes sont saisies dans le désordre puis remises en ordre ; le contenu signé est comparé à ce que publie la passerelle |
| Versions, journal | Trois versions affichées avec l'ancre ; un refus retrouvé au journal avec son code |
| (ajouté) La configuration vit | Une deuxième version abaisse un quorum : dans le wallet, une validation suffit désormais. Une version que les règles refusent reste en rédaction. Un administrateur seul ne publie rien |
| (ajouté) Le serveur n'est pas cru sur parole | Empreinte annoncée fausse, clé substituée dans une demande d'enrôlement, demande mal signée |

Dix tests dans Chromium ; s'y ajoutent les tests unitaires du document de travail et des différences entre versions.

### 3. Écarts par rapport au plan

| Écart | Raison |
|---|---|
| Pas de pages séparées « utilisateurs », « groupes », « comptes » : ce sont les sections de la page d'un brouillon | Rien de tout cela ne se modifie hors d'un brouillon ; la version en vigueur se lit à « Versions » |
| Page « Accueil » et invitations, absentes de la liste du plan | Enrôlement par invitation (lot 4, décision 1.2) |

### 4. Questions ouvertes

- Remplacer la clé d'une personne inscrite, ou lui en donner une seconde, depuis l'écran.
- Montrer les différences aussi pendant la rédaction, avant de figer.
- Essai sur Sepolia (lot 3) : toujours en attente d'un point d'accès et d'ETH de test ; il peut maintenant se faire depuis les écrans.
- Lancement en une commande et rangement des secrets : lot 7.

## Lot 7 — 26/11/2026

Aucune version n'a changé ; aucune dépendance n'a été ajoutée. Le lot se joue sur la chaîne locale ; l'essai sur Sepolia vient dans un second temps, à la demande.

### 1. Vérifications faites par un essai

| Point | Résultat |
|---|---|
| `anvil --state <fichier>` garde-t-il la chaîne d'un lancement à l'autre ? | Oui après un arrêt normal (SIGTERM) : blocs, soldes, reçus et numéros d'ordre se retrouvent. Non après un arrêt brutal (SIGKILL), sauf avec `--state-interval 1`, qui écrit l'état chaque seconde : c'est le réglage retenu |
| Le Node.js d'Ubuntu 26.04 convient-il à Angular 22 ? | Non : le système propose 22.22.1, Angular CLI 22.3.0 exige 22.22.3 ou plus, 24.15 ou plus, ou 26. Le poste de développement avait reçu Node.js 24.18.0 d'un dépôt tiers. D'où la décision 2.9 |
| Adresses de téléchargement du JDK, de Foundry et de Node.js | Éprouvées pour `x86_64` ; celles pour `aarch64` répondent, sans avoir été installées |
| `cast send` et `eth_sendTransaction` depuis un compte de départ d'anvil | Acceptés par le nœud local ; c'est ce que fait `run_local.py fund` |
| Comment savoir si un port local est pris ? | Sur ce poste (WSL en réseau « miroir »), une connexion à un port local où rien n'écoute n'est pas refusée : elle attend. Le lancement local essaie donc de prendre le port, ce qui répond tout de suite |
| La version locale sur ses ports par défaut | Lancée sur ce poste avec le jeu de démonstration, deux postes ouverts dans Chromium par `http://localhost:4200` et `4201`, puis arrêtée et effacée |

### 2. Choix faits en cours de lot

**2.1 — Une commande, des sous-commandes.** `python tools/run_local.py start` démarre, `stop` arrête ; s'y ajoutent `status`, `anchor`, `fund`, `balance`, `reset`. Les noms de commandes sont en anglais, comme les identifiants du code ; tout ce que la commande écrit est en français.

**2.2 — Des processus détachés, retrouvés par numéro et instant de démarrage.** `start` rend la main quand tout répond ; les processus lui survivent. Chacun est enregistré avec son numéro et l'instant de démarrage que donne le noyau : `stop` ne peut pas viser un autre programme qui aurait repris le numéro. Aucun arrêt par motif de nom.

**2.3 — `start` lance ce qui ne tourne pas.** Relancé alors que tout tourne, il ne fait rien ; après la panne d'un service, il relance ce service seul. Un port pris est signalé avant le lancement du service concerné.

**2.4 — Le mode se fixe au premier lancement** : jeu de démonstration, ou mise en service à l'écran. Le jeu de démonstration est mis en place par l'API du serveur de workflows, avec les clés de test publiques (`tools/proof/demo.py`, le même que pour les tests du wallet).

**2.5 — Un poste par personne.** Le navigateur range une clé par origine web. Plutôt que d'exiger sept profils de navigateur, la commande sert la même application sur plusieurs ports : wallets sur les ports pairs à partir de 4200, concepteurs sur les ports impairs à partir de 4201. Les serveurs n'admettent que ces origines. C'est une commodité de démonstration : en exploitation, chacun a son poste et il n'y a que deux origines (limite 31).

**2.6 — Les applications sont servies construites**, par un serveur de fichiers de l'outillage, et non par `ng serve` : c'est l'artefact livré qui est montré. Ce serveur de fichiers n'est pas un serveur de production.

**2.7 — La version locale tourne sur sa copie des constructions** (`var/run/artifacts`), refaite à chaque `start` où rien ne tourne. Reconstruire le dépôt ou lancer les tests pendant une démonstration ne lui retire donc rien ; `start` ne reconstruit pas tant que des processus tournent.

**2.8 — Secrets tirés au hasard, par installation**, dans `var/run/secrets.json` (lisible du seul propriétaire), remis à chaque service par son environnement et jamais par sa ligne de commande. Cela clôt la question ouverte des lots 2 et 4. Les secrets de test, publics, restent ceux des seuls tests.

**2.9 — L'installation tient en un script, sans administrateur.** `tools/install.sh` installe le JDK, Foundry, Angular CLI, l'environnement Python, Chromium et les dépendances Angular dans l'espace de l'utilisateur, et un Node.js si celui du poste manque ou ne convient pas. `env.sh` n'exige plus Maven (le wrapper suffit) et connaît le Node.js de l'utilisateur. Restent à l'administrateur : git, curl, tar, Python avec `venv`, et les bibliothèques du système dont Chromium a besoin sur un poste sans environnement graphique.

**2.10 — L'ancre s'inscrit à la main.** En mise en service à l'écran, la passerelle n'est lancée que par `run_local.py anchor <empreinte>`. La commande `status` montre l'empreinte qu'annonce le serveur de workflows, mais ne l'inscrit jamais d'elle-même : c'est à l'exploitant de la comparer à l'écran de l'administrateur. Une ancre qui n'a rien fait accepter se remplace ; ensuite, elle ne se change plus.

**2.11 — La chaîne locale est gardée** (`var/anvil/state.json`) : sans cela, un arrêt effacerait les soldes et les numéros d'ordre que la passerelle et le serveur de workflows, eux, n'oublient pas.

**2.12 — Réglages par défaut des services.** La version locale tourne avec les intervalles par défaut (reprise et suivi toutes les deux secondes), pas avec les intervalles raccourcis des tests.

**2.13 — Validité d'une minute.** Le wallet propose « 1 minute » parmi les durées de validité, pour que l'expiration se démontre sans attendre une heure.

**2.14 — Le poste vierge est joué par un conteneur** (`tools/fresh-install`) : une image Ubuntu 26.04 avec les seuls prérequis, le dépôt tel que git le donne, un utilisateur sans droits qui lance `tools/install.sh`, puis les trois suites et la version locale. Le fichier qui construit l'image suit la procédure de `EXPLOITATION.md` ligne à ligne.

### 3. Critère d'acceptation du lot

| Critère du plan | Tenu par |
|---|---|
| Lancement en une commande | `python tools/run_local.py start` et `stop`. `tools/tests/test_run_local.py` appelle la commande comme depuis un terminal : tout démarre avec le jeu de démonstration ; chaque service ne reçoit que ses secrets ; arrêt puis reprise avec la chaîne, les clés et l'historique ; service tué puis relancé seul ; port pris signalé ; `reset` sous confirmation |
| Scénario de démonstration | `docs/DEMONSTRATION.md`, à suivre à la main. Ses actes 1 à 3 (transfert à cinq signatures constaté sur le nœud, rejet, expiration) sont joués dans Chromium sur la version lancée par la commande, un poste par personne ; les suivants le sont par les tests des lots 5 et 6 |
| Mise en service à l'écran | Même fichier de tests : sans jeu de démonstration, la passerelle ne démarre qu'avec l'ancre lue à l'écran du concepteur ; une ancre fausse ne fait rien accepter et se corrige ; une fois la configuration en place, l'ancre ne se change plus |
| Documentation | `EXPLOITATION.md` (installer, lancer en une commande, données, secrets, pannes), `DEMONSTRATION.md`, `README.md` |
| Sur un poste vierge : installation selon la procédure, puis scénario complet | `bash tools/fresh-install/run.sh` : un conteneur Ubuntu 26.04 avec les seuls prérequis, `tools/install.sh` lancé par un utilisateur sans droits, les trois suites, puis `run_local.py start --demo`. **Pas encore tenu.** Premier essai : l'installation est passée jusqu'aux outils Python (Node.js, JDK, Foundry et Angular CLI téléchargés, avec reprises automatiques), puis Chromium n'a pas pu s'installer, faute de `libatomic1` sur un Ubuntu minimal ; ce paquet a été ajouté aux prérequis. Second essai interrompu avant sa fin, avec la session. Les trois suites et `run_local.py start --demo` n'ont donc pas encore tourné sur le poste vierge : l'essai est à refaire |

Ce que la preuve ne couvre pas : un vrai poste WSL neuf (le poste vierge est un conteneur Linux), et un navigateur Windows tenu par une personne (les écrans sont pilotés dans un Chromium sans affichage).

### 4. Écarts par rapport au plan

| Écart | Raison |
|---|---|
| `python tools/run_local.py` seul ne lance rien : il faut `start` | Une même commande démarre, arrête et décrit (2.1) |
| Sept adresses au lieu de deux, avec le jeu de démonstration | Un poste par personne dans un seul navigateur (2.5) ; « un profil de navigateur ou une fenêtre privée par personne », prévu par le plan, reste possible avec `--wallets 1 --designers 1` |
| Le script d'installation et le conteneur de poste vierge, absents du plan | Sans eux, « installation selon la procédure » ne se vérifiait pas |

### 5. Questions ouvertes

- **Sepolia**, dans un second temps : il faudra un point d'accès (URL d'un fournisseur), de l'ETH de test sur l'adresse du compte, et une option du lancement local pour donner ce point d'accès à la passerelle (`gateway.networks.sepolia.rpc-url`). Le concepteur sait déjà déclarer le réseau.
- L'accès depuis un navigateur Windows à la version lancée sous WSL repose sur le partage de `localhost` entre Windows et WSL (réseau « miroir » sur ce poste) : il n'a pas été éprouvé, les tests pilotant un Chromium lancé sous WSL.
- Déploiement (Docker Compose, TLS, cloisonnement réseau) : hors du prototype local.

## Après le lot 7 — concepteur en schéma — 27/11/2026

À la demande de l'utilisateur : un concepteur plus visuel, avec un schéma du workflow et une construction par ajout de briques. Seuls les écrans du concepteur changent : ni le protocole, ni les objets signés, ni les règles, ni les interfaces des serveurs. Aucune dépendance n'a été ajoutée.

### 1. Choix faits

**1.1 — Un workflow est une chaîne de briques** : Création (groupe initiateur, une signature : l'intention) → une brique par étape de validation (groupe, quorum, membres) → Envoi (groupe d'envoi, une signature : l'ordre d'envoi) → Passerelle de signature (compte, réseau, adresse). La dernière brique n'est pas une étape du workflow : elle rappelle où il aboutit. Sous le schéma, la ligne du plan (`grp-a×1 → … → grp-send`) et le nombre de signatures qu'une transaction demande, toutes de personnes différentes.

**1.2 — Les briques sont les groupes.** Une palette montre chaque groupe avec son nombre de membres. Le déposer sur un emplacement « + » insère une étape à cet endroit ; sur une brique, il en remplace le groupe. Une étape se déplace par sa poignée. Le glisser-déposer est celui du navigateur (HTML5), sans bibliothèque. Tout ce qui se glisse se fait aussi sans glisser : « + » de la palette (ajout en dernière étape), « + » des emplacements, listes, flèches, « ✕ ».

**1.3 — Le schéma n'est qu'une présentation.** Il modifie le même document de travail que l'éditeur en tableau qu'il remplace, et la version se fige, se relit et se signe comme avant, par `fw-sign-panel`. Le test « serveur malhonnête » du lot 6 couvre toujours ce qui est signé.

**1.4 — Indications de saisie, pas de règles.** La décision 1.4 du lot 6 disait que l'éditeur ne juge pas. Le schéma signale désormais, en orange, un groupe absent, vide, ou plus petit que le quorum de l'étape. Ce sont des aides : rien n'est bloqué, et la règle entière reste celle de `custody-rules` (`CFG_WORKFLOW_UNSATISFIABLE`, qui tient compte des groupes qui se recouvrent), appliquée quand la version est figée. La règle n'est pas recodée en TypeScript.

**1.5 — À l'approbation, avant et après.** Pour chaque workflow ajouté, modifié ou retiré, l'écran dessine le schéma de la version précédente (lue auprès de la passerelle) et celui de la version figée (vérifiée dans le navigateur) ; les briques qui diffèrent sont surlignées. La liste « Ce qui change » reste, inchangée : c'est elle que reprend le panneau de signature.

**1.6 — Groupes en cartes**, les membres en pastilles à cocher. Les cases restent des cases : mêmes noms de champ, même comportement.

**1.7 — La page du concepteur est plus large** (76 rem au lieu de 60) ; un schéma trop long défile horizontalement au lieu de passer à la ligne.

### 2. Vérification

| Quoi | Tenu par |
|---|---|
| Insérer, déplacer, retirer, compter | `draft-model.spec.ts` (`insertStep`, `moveStepToSlot`, `signaturesNeeded`, `changedWorkflows`) |
| Le schéma en lecture et en édition, boutons, glisser-déposer, indications, mise en évidence | `workflow-builder.spec.ts` |
| À l'écran, dans Chromium | `tools/tests/test_designer.py` : le workflow de la démonstration est composé au bouton et en glissant des groupes de la palette, une étape est déplacée par sa poignée, puis le tout est figé, approuvé et joué dans le wallet ; la deuxième version montre ses deux schémas, seule la brique de l'étape 2 surlignée |
| Rendu | Captures d'écran prises sur une version locale lancée à part (`--var` dans un dossier temporaire, ports décalés) |

### 3. Questions ouvertes

- Le schéma n'existe que dans le concepteur. Le wallet pourrait montrer, sur la page d'une transaction, le même schéma avec l'avancement de chaque étape.
- Montrer le schéma « avant / après » aussi pendant la rédaction, avant de figer (question déjà ouverte au lot 6 pour la liste des différences).

