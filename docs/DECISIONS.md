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

