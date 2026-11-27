# Architecture du code

État au lot 7 (26/11/2026). Ce document dit où se trouve chaque chose dans le dépôt, comment les modules dépendent les uns des autres et quelles conventions suit le code. Les composants vus de l'extérieur sont dans `ARCHITECTURE.md`.

## 1. Arborescence

```
flowWallet/
  README.md               point d'entrée
  PLAN-PROTOTYPE.md       le plan en vigueur
  CLAUDE.md               repères pour les sessions de travail
  env.sh                  environnement de développement (à sourcer)
  docs/                   documentation (ce dossier)
  protocol/
    schemas/              schémas JSON des objets signés
    vectors/              vecteurs de test communs aux trois langages
  backend/                Java : un projet Maven à huit modules, avec wrapper
  frontend/               TypeScript : un espace de travail Angular à trois projets
  tools/                  Python : implémentation indépendante, vecteurs, jeu de démonstration, tests par l'API et dans le navigateur, installation et lancement local
  var/                    données locales ; hors git
  documents/              documents de cadrage ; hors git
```

## 2. Backend — `backend/`

Projet Maven multi-modules. Parent : `spring-boot-starter-parent` ; identité `io.flowwallet:flowwallet-backend`. Le wrapper (`./mvnw`) télécharge Maven au premier lancement.

### 2.1 Modules et dépendances

```mermaid
flowchart BT
    CP["custody-protocol<br/>(aucune dépendance)"]
    CR["custody-rules"] --> CP
    HA["hsm-api<br/>(aucune dépendance)"]
    CE["chain-evm<br/>(web3j, BouncyCastle)"]
    WS["workflow-server"] --> CP
    WS --> CR
    GW["signing-gateway"] --> CP
    GW --> CR
    GW --> CE
    GW --> HA
    HS["hsm-simulator<br/>(BouncyCastle)"] --> HA
    SS["service-support<br/>(base locale, requêtes, refus)"] --> CP
    GW --> SS
    WS --> SS
    CE -.->|"tests"| CP
    CE -.->|"tests"| HA
```

Règles de dépendance :

- `workflow-server` ne dépend ni de `hsm-api`, ni de `chain-evm`, ni de web3j, même indirectement. La règle `bannedDependencies` du plugin enforcer fait échouer la construction dans le cas contraire (`workflow-server/pom.xml`).
- web3j n'apparaît que dans `chain-evm`.
- `custody-protocol` n'a aucune dépendance en production : la vérification n'utilise que le JDK.
- `custody-rules` ne dépend que de `custody-protocol` : les règles restent pures (ni Spring, ni base, ni réseau).
- Les serveurs ne signent jamais d'objet du protocole : le code de signature Java n'existe que dans les sources de test.

### 2.2 Contenu des modules

**`custody-protocol`** — paquet `io.flowwallet.custody.protocol`

| Classe | Rôle |
|---|---|
| `StrictJson` | Analyseur JSON strict, écrit à la main ; rend des `JsonValue` |
| `JsonValue` | Valeurs JSON : `JsonObject`, `JsonArray`, `JsonString`, `JsonInt`, `JsonBool`, `JsonNull` |
| `StrictJsonException` | L'entrée n'est pas du JSON strict |
| `Base64Url` | Base64url strict |
| `Hashes` | SHA-256 en hexadécimal |
| `KeyEntry` | Clé publique inscrite (`alg`, `pub`) et son identifiant (`kid`) |
| `Envelope` | Enveloppe lue : octets du contenu, contenu, signatures, empreinte |
| `EnvelopeCodec` | Lecture et contrôles de forme d'une enveloppe |
| `EnvelopeVerifier` | Vérification des signatures : toutes les clés inscrites, aucune autre |
| `Es256` | Clé publique P-256 à partir du point brut ; vérification d'une signature brute par le JDK |
| `ErrorCode`, `ProtocolException` | Codes de refus et exception qui les porte |

Paquet `io.flowwallet.custody.protocol.objects` (lot 1) — les objets et le contrôle de leur forme :

| Classe | Rôle |
|---|---|
| `SignedObject`, `ObjectHeader` | Ce que tous les objets ont en commun : champs communs, empreinte, signataire |
| `ConfigVersion` | Une version de configuration, avec `Person`, `Group`, `Network`, `Account`, `Workflow`, `Step` et les recherches par identifiant |
| `ConfigApproval`, `Enrolment`, `Login`, `Intent`, `Validation`, `SendOrder`, `Cancellation` | Les autres types d'objets |
| `ObjectReader` | Lit l'objet d'une enveloppe et contrôle sa forme ; refus `OBJ_*` |
| `Fields` | Lecture contrôlée des champs d'un objet JSON : manquant, mal formé, inconnu |

Tests : `StrictJsonVectorsTest`, `EnvelopeVectorsTest` (vecteurs communs), `JoseCrossCheckTest` (contre-vérification par Nimbus), `ObjectVectorsTest` (forme des objets), `ProofTool` (outil en ligne de commande appelé par les tests Python ; il sait signer, et pour cette raison reste dans les sources de test).

**`custody-rules`** — paquet `io.flowwallet.custody.rules` (lot 1)

| Classe | Rôle |
|---|---|
| `ConfigChain` | Chaîne des versions, vérifiée depuis l'ancre ; immuable. `start` ouvre la chaîne, `append` la prolonge ; refus `CFG_*` |
| `ConfigRules` | Règles de publication d'une version, dont la recherche d'une affectation de personnes distinctes pour chaque workflow |
| `TransactionRules` | Règles d'une transaction : `admitIntent`, `openIntent`, `admitValidation`, `admitCancellation`, `progress` (serveur de workflows) et `verifyDossier` (passerelle) ; refus `TX_*` |
| `TransactionRules.IntentContext` | Une intention et ce que la version citée dit d'elle : créateur, compte, réseau, workflow |
| `TransactionRules.Dossier`, `VerifiedDossier` | Le dossier d'autorisation reçu, et ce que la passerelle en tire pour construire la transaction |
| `TransactionRules.Progress`, `State` | Avancement d'une transaction |
| `SignedObjects` | Lire un objet signé d'un type attendu, puis vérifier ses signatures |

Tests : `ConfigChainVectorsTest`, `TransactionVectorsTest` (vecteurs construits en Python), `RuleCoverageTest` (chaque code de refus des règles est atteint par un test).

**`hsm-api`** — paquet `io.flowwallet.hsm.api`

| Classe | Rôle |
|---|---|
| `HsmClient` | Contrat du HSM : `createKey`, `publicKey`, `signDigest` |
| `HsmException` | Refus ou panne du HSM, avec sa raison : `UNAUTHORIZED`, `KEY_UNKNOWN`, `DIGEST_INVALID`, `REQUEST_INVALID`, `UNAVAILABLE` |

**`chain-evm`** — paquet `io.flowwallet.chain.evm`

| Classe | Rôle |
|---|---|
| `Eip1559Transfer` | Les champs d'un transfert d'ETH, contrôlés à la construction |
| `UnsignedTransaction` | Transaction construite ; octets à signer et condensat |
| `SignatureAssembler` | Assemble une signature brute venue du HSM : forme basse de `s`, indice de récupération, contrôle de l'adresse ; adresse d'une clé publique |
| `SignedTransaction` | Octets signés, identifiant de la transaction |
| `EvmRpc` | Accès JSON-RPC : réseau, nonce, solde, frais de base, diffusion, reçu |

Tests : `Eip1559VectorsTest` (référence eth-account) ; `LocalNodeTransferIT` (nœud anvil réel, lancé par `AnvilNode`, signature par `InMemoryHsm`). Les tests `*IT` tournent à la phase `verify` (plugin failsafe).

**`hsm-simulator`** — paquet `io.flowwallet.hsm.simulator` (lot 2)

| Classe | Rôle |
|---|---|
| `HsmSimulatorApplication`, `StatusController` | Point d'entrée Spring Boot ; point d'état |
| `HsmProperties` | Réglages : jeton d'accès, clé maîtresse, dossier de données ; le service ne démarre pas sans les deux secrets |
| `HsmConfiguration` | Assemblage : horloge, aléa, journal, magasin, coffre |
| `AccessTokenFilter` | Refuse et consigne tout appel sans le jeton ; seul le point d'état est ouvert |
| `KeysController` | Interface HTTP des trois opérations ; traduit les refus en réponses |
| `KeyVault` | Le HSM lui-même : implémente `HsmClient`, consigne chaque opération avant de rendre son résultat |
| `EncryptedKeyStore` | Magasin de clés : un fichier, chaque clé privée chiffrée en AES-256-GCM sous la clé maîtresse |
| `Journal` | Journal en lignes JSON chaînées par leur empreinte ; vérifié au démarrage |
| `Secp256k1` | Création de clé, clé publique, signature déterministe (BouncyCastle) |

Le sens des dépendances internes : `KeysController` → `KeyVault` → `EncryptedKeyStore`, `Journal`, `Secp256k1`. Aucune classe ne rend une clé privée hors du paquet ; hors du contrôle de démarrage du magasin, `EncryptedKeyStore.privateKey` n'est appelée que par `KeyVault.signDigest`, qui efface le tableau aussitôt.

Tests : `Secp256k1Test` (référence eth-account), `EncryptedKeyStoreTest`, `JournalTest`, `KeyVaultTest`, `HsmPropertiesTest`, `HsmApiTest` (critère du lot, à travers HTTP ; `HttpHsmClient` y joue le contrat `HsmClient` comme le fera la passerelle), `HsmSimulatorApplicationTest`.

Réglages : `src/main/resources/application.properties` ; les secrets viennent des variables d'environnement `HSM_ACCESS_TOKEN` et `HSM_MASTER_KEY`.

**`service-support`** — paquet `io.flowwallet.support` (lot 3)

| Classe | Rôle |
|---|---|
| `LocalDatabaseConfiguration` | PostgreSQL embarqué du service : lancé et arrêté avec lui ; arrête celui qu'un lancement tué brutalement aurait laissé |
| `StrictBody` | Corps de requête lu en JSON strict, membre par membre ; enveloppes en base64url |
| `ApiException`, `RefusalHandler` | Refus avec statut et code ; réponse `{"error":"CODE"}` ; un refus du protocole donne 422 |
| `Tokens` | Lecture de l'en-tête `Authorization`, comparaison en temps constant, tirage |
| `JsonText` | Écrit en texte JSON une valeur lue strictement (brouillons) ; jamais un contenu signé |

**`signing-gateway`** — paquet `io.flowwallet.gateway` (lot 3)

| Classe | Rôle |
|---|---|
| `SigningGatewayApplication`, `StatusController` | Point d'entrée ; point d'état |
| `GatewayProperties`, `GatewayConfiguration` | Réglages (ancre, jetons, HSM, nœuds) ; assemblage |
| `AccessFilter` | Contrôle 0 : jeton exigé hors des trois lectures publiques ; taille des requêtes bornée |
| `GatewayController` | Interface HTTP : configuration, clés, soldes, exécutions, journal |
| `ConfigStore` | La chaîne de configuration : publication, relecture et revérification au démarrage, contrôle des adresses de comptes auprès du HSM |
| `ExecutionService` | Le chemin de signature : contrôles 1 à 12, reprise (`advance`, `resumeAll`), remplacement |
| `ExecutionResumer` | Reprise périodique des exécutions en cours |
| `Execution`, `ExecutionRepository` | Exécution, ses tentatives, ses états ; accès à la base, verrou du compte |
| `GatewayJournal` | Contrôle 13 : une ligne par issue |
| `HttpHsmClient` | Le contrat `HsmClient` à travers HTTP ; seul code de production qui détient le jeton du HSM |
| `NodeRegistry` | Points d'accès JSON-RPC par réseau |
| `GatewayCodes` | Codes de refus `GW_*` |

Le sens des appels : `GatewayController` → `ConfigStore`, `ExecutionService` → `TransactionRules` (custody-rules), `ExecutionRepository`, `HsmClient`, `NodeRegistry` → `EvmRpc` (chain-evm). Schéma de la base : `src/main/resources/db/migration/V1__gateway.sql`.

Tests : `GatewayIT` — le service entier à travers HTTP, avec PostgreSQL embarqué, nœud anvil réel et HSM de test (`TestHsm`) ; il rejoue tous les dossiers de `transactions.json` et éprouve chaque contrôle propre à la passerelle.

**`workflow-server`** — paquet `io.flowwallet.workflow` (lot 4)

| Classe | Rôle |
|---|---|
| `WorkflowServerApplication`, `StatusController` | Point d'entrée ; point d'état |
| `WorkflowProperties`, `WorkflowConfiguration` | Réglages (passerelle, code d'initialisation, origines web) ; assemblage |
| `SessionFilter`, `Caller` | Exige une session hors des chemins ouverts ; la personne connectée, son rôle, et le contrôle « l'objet est signé par celui qui le présente » |
| `ApiController` | Interface HTTP ; chaque opération est consignée avec son issue |
| `Onboarding` | Initialisation (version initiale, ancre) et enrôlement (invitations, demandes) |
| `Sessions` | Connexion par défi signé ; sessions |
| `ChainStore` | Copie de la chaîne de configuration, revérifiée au démarrage |
| `Drafts` | Brouillons : modifier, figer, approuver, publier ; obsolescence |
| `Transactions` | Cycle de vie d'une transaction : créer, valider ou rejeter, annuler, envoyer, suivre ; tâches |
| `TransactionTracker` | Suivi périodique : expirations, issue des envois |
| `Gateway`, `HttpGateway` | Ce que le serveur attend de la passerelle ; son client HTTP |
| `AuditLog` | Journal ; `audited` exécute une opération et consigne son issue |
| `ApiCodes` | Codes de refus `API_*` |

Le sens des appels : `ApiController` → `Onboarding`, `Sessions`, `Drafts`, `Transactions` → `ConfigChain`, `TransactionRules` (custody-rules), `Gateway`, base. Aucune de ces classes ne connaît le HSM ni la blockchain : le module ne peut pas en dépendre (règle enforcer). Schéma de la base : `src/main/resources/db/migration/V1__workflow.sql`.

`Drafts` et `Transactions` s'excluent l'une l'autre par des méthodes `synchronized` : le serveur de workflows tourne en un seul exemplaire.

Tests : `WorkflowApiTest` — le service entier à travers HTTP, avec PostgreSQL embarqué et une passerelle de test dont on règle les réponses (`FakeGateway`) ; les objets signés viennent des vecteurs, les connexions sont signées par `TestSigner`.

Réglages : `src/main/resources/application.properties` ; les secrets viennent de `WORKFLOW_GATEWAY_ACCESS_TOKEN` et `WORKFLOW_BOOTSTRAP_CODE`.

## 3. Frontend — `frontend/`

Espace de travail Angular (`angular.json`), composants autonomes, tests par Vitest.

| Projet | Type | Racine | Préfixe des composants |
|---|---|---|---|
| `wallet` | Application, port 4200 | `projects/wallet` | `wallet-` |
| `designer` | Application, port 4201 | `projects/designer` | `designer-` |
| `shared` | Bibliothèque | `projects/shared` | `fw-` |

Les applications importent la bibliothèque par son nom (`import { … } from 'shared'`) ; `tsconfig.json` fait pointer ce nom sur les sources (`projects/shared/src/public-api.ts`) : pas besoin de construire la bibliothèque avant les applications.

### 3.1 Bibliothèque partagée — `projects/shared/src/lib`

| Fichier | Rôle |
|---|---|
| `crypto/bytes.ts` | Type `Bytes`, UTF-8, aléa, SHA-256 |
| `crypto/base64url.ts` | Base64url strict |
| `crypto/strict-json.ts` | Analyseur JSON strict, même découpage que `StrictJson.java` |
| `crypto/keys.ts` | `KeyEntry`, identifiant de clé, import d'une clé publique ES256 |
| `crypto/signer.ts` | Interface `Signer` ; `WebCryptoSigner` |
| `crypto/envelope.ts` | `parseEnvelope`, `verifyEnvelope`, `openEnvelope`, `signEnvelope` |
| `crypto/key-file.ts` | `createKeyFile`, `openKeyFile` |
| `crypto/browser-support.ts` | Contrôle du navigateur |
| `crypto/errors.ts` | `ProtocolError` et ses codes |
| `crypto/vectors.spec.ts` | Vecteurs communs rejoués sous Node |
| `crypto/key-vault.ts` | Rangement de l'identité dans IndexedDB : `loadIdentity`, `storeIdentity`, `clearIdentity` |
| `protocol/objects.ts` | Types des contenus signés ; `newObjectId`, `encodeContent`, `nowSeconds` |
| `protocol/amounts.ts` | `ethToWei`, `weiToEth` (entiers seulement), dates, abréviation d'une empreinte |
| `protocol/verify.ts` | `checkSigned` : un objet reçu du serveur, vérifié contre une version de configuration ; `readEnrolment` : une demande d'enrôlement relue |
| `api/app-config.ts` | `AppConfig`, jeton `APP_CONFIG`, `loadAppConfig` (lit `config.json`) |
| `api/api-client.ts` | `ApiClient` : une méthode par appel du serveur de workflows ; `ApiError` ; `SessionStore` ; types des réponses |
| `api/gateway-reader.ts` | `GatewayReader` : version courante et chaîne, lues auprès de la passerelle, empreintes recalculées |
| `api/config.service.ts` | `ConfigService` : la version courante, en signal |
| `session/identity.service.ts` | `IdentityService` : identité rangée, session, `sign`, `login`, `logout`, `adopt`, `forget` |
| `session/guards.ts` | Gardes `requireKey`, `requireSession` |
| `ui/sign-panel.ts` | `fw-sign-panel` : « Ce que vous allez signer » |
| `ui/key-setup.ts` | `fw-key-setup` : créer ou importer sa clé, export obligatoire, demande d'enrôlement |
| `ui/login-form.ts`, `ui/my-key.ts` | `fw-login-form`, `fw-my-key` |
| `ui/browser-support-panel.ts` | Composant `fw-browser-support` |
| `ui/messages.ts` | Libellés français des états et des codes de refus |
| `protocol/*.spec.ts`, `ui/messages.spec.ts` | Tests unitaires : montants, vérification des objets reçus, libellés |
| `../styles/base.css` | Feuille de style commune, déclarée dans `angular.json` pour les deux applications |

Le dossier `crypto` ne dépend pas d'Angular : c'est ce qui permet de l'empaqueter seul dans la page de preuve.

Dépendances internes, dans un seul sens : `ui` → `session` → `api` → `protocol` → `crypto`.

Trois conventions des écrans :

- **Signer passe par `fw-sign-panel`.** Une page compose un contenu, le donne au panneau avec un résumé, et reçoit l'enveloppe signée. Aucune page n'appelle `signEnvelope` elle-même.
- **Un code sans libellé s'affiche tel quel** (`describeError`) : mieux vaut un code exact qu'un message vague. Un libellé est toujours suivi de son code.
- **Sélecteurs stables.** Les champs portent un `name`, les valeurs que lisent les tests un `data-testid`. Sur un champ lié par `ngModel` hors d'un formulaire, un nom calculé s'écrit `[attr.name]` : `[name]` y désigne l'entrée de la directive, pas l'attribut.

### 3.2 Applications — `projects/wallet/src/app`, `projects/designer/src/app`

| Fichier | Rôle |
|---|---|
| `../main.ts` | Lit `config.json`, puis lance l'application avec `APP_CONFIG` |
| `../../public/config.json` | Adresses des serveurs en local ; remplacé au déploiement et dans les tests |
| `app.ts`, `app.html` | Cadre : bandeau, navigation, personne connectée, rappel de la version courante |
| `app.config.ts` | Fournisseurs : routeur, langue française |
| `app.routes.ts` | Pages et gardes |
| `pages/first-connection.ts`, `login.ts`, `my-key.ts` | Les trois pages communes, posées sur les composants de `shared` |

Pages du wallet (`projects/wallet/src/app/pages`) :

| Fichier | Rôle |
|---|---|
| `tasks.ts` | Mes tâches |
| `new-transaction.ts` | Composer et signer une intention |
| `transaction.ts` | Détail, signatures revérifiées, valider, rejeter, envoyer, annuler |
| `history.ts` | Historique |

Pages du concepteur (`projects/designer/src/app/pages`) :

| Fichier | Rôle |
|---|---|
| `bootstrap.ts` | Initialisation : version initiale, ancre |
| `home.ts` | Accueil : à approuver, brouillons, invitations, demandes d'enrôlement |
| `draft.ts`, `draft.html` | Un brouillon : rédaction (dont le schéma des workflows), figer, approuver |
| `draft-model.ts` | Document de travail d'un brouillon ; un workflow écrit sur une ligne ; insertion et déplacement d'étapes (`insertStep`, `moveStepToSlot`), nombre de signatures (`signaturesNeeded`) ; `describeChanges` et `changedWorkflows` : ce qu'une version change par rapport à celle qu'elle suit |

Composant du concepteur (`projects/designer/src/app/workflow`) :

| Fichier | Rôle |
|---|---|
| `workflow-builder.ts`, `workflow-builder.html` | `designer-workflow-builder` : un workflow en schéma de briques. En édition (`editable`) : palette des groupes, emplacements « + », glisser-déposer natif du navigateur (sans bibliothèque), boutons équivalents pour tout ce qui se glisse, indications de saisie. En lecture : le même schéma, et avec `compareWith` les briques qui diffèrent du workflow d'avant sont surlignées |

Le schéma modifie le workflow sur place, comme le reste du document de travail, et le signale par `changed`. Constaté à l'essai : un composant enfant ne se redessine que si l'une de ses entrées change ; la page lui passe donc `revision`, un compteur qu'elle augmente à chaque modification (membre coché, groupe retiré). Les styles du schéma sont dans `projects/designer/src/styles.css`.
| `versions.ts` | Chaîne des versions |
| `journal.ts` | Journal du serveur de workflows |

Les pages sont des composants autonomes à signaux, sans zone. Une page qui suit un état qui change par l'action des autres (tâches, transaction, brouillon figé) se relit toutes les deux secondes et arrête son minuteur à sa destruction.

### 3.3 Page de preuve — `frontend/proof-harness`

| Fichier | Rôle |
|---|---|
| `main.ts` | Expose `window.custodyProof` : vérifier, créer une clé et signer, créer et ouvrir un fichier de clé, lire du JSON strict |
| `build.mjs` | Empaquette `main.ts` avec esbuild dans `dist/proof-harness/` |
| `tsconfig.json` | Contrôle des types (esbuild ne les vérifie pas) |

Elle ne fait partie d'aucune application et n'est servie que par les tests (`tools/proof/chromium.py`).

## 4. Outillage — `tools/`

| Fichier | Rôle |
|---|---|
| `custody/strictjson.py` | Lecture JSON stricte (module standard durci) |
| `custody/b64.py` | Base64url strict |
| `custody/envelope.py` | Lire, vérifier, signer une enveloppe |
| `custody/keyfile.py` | Créer et ouvrir un fichier de clé |
| `custody/objects.py` | Constructeurs des contenus signés |
| `custody/errors.py` | `ProtocolError` et ses codes |
| `gen_vectors.py` | Lanceur des producteurs de vecteurs |
| `vectorgen/base.py` | Clés de test, enveloppes fabriquées à la main, écriture des fichiers |
| `vectorgen/envelopes.py`, `strict_json.py`, `keyfiles.py`, `eip1559.py` | Producteurs du lot 0, un par fichier de vecteurs |
| `vectorgen/world.py` | Le monde des vecteurs de règles : personnages, configuration de test, chaînes |
| `vectorgen/object_forms.py`, `config_chains.py`, `transactions.py` | Producteurs du lot 1 : forme des objets, chaînes de configuration, transactions |
| `proof/java_tool.py` | Compile et appelle `ProofTool` (Java) |
| `proof/chromium.py` | Construit, sert et pilote la page de preuve (Playwright) |
| `proof/hsm.py` | Construit le HSM simulé, le lance comme un vrai processus sur un port libre, l'appelle |
| `proof/stack.py` | Lance nœud anvil, HSM simulé, passerelle et serveur de workflows comme de vrais processus ; relais JSON-RPC qui peut retenir la diffusion |
| `proof/scenario.py` | Le scénario de démonstration, construit et signé à l'instant courant |
| `proof/demo.py` | Jeu de démonstration : met une pile en service par l'API (enrôlements, initialisation, configuration publiée), écrit les fichiers de clé des personnages |
| `proof/webapps.py` | Construit les deux applications et sert chacune sur sa propre origine, avec son `config.json` ; sert aux tests et au lancement local |
| `tests/conftest.py` | Fixtures : vecteurs, outil Java, Chromium |
| `tests/test_vectors_python.py` | Vecteurs communs rejoués en Python |
| `tests/test_proof_browser.py` | Vecteurs communs rejoués dans Chromium |
| `tests/test_proof_cross.py` | Preuves croisées sur signatures fraîches |
| `tests/test_hsm_simulator.py` | Le HSM simulé de l'extérieur : signature vérifiée par eth-account, refus sans jeton, redémarrage, refus de démarrer |
| `tests/test_gateway.py` | La passerelle de l'extérieur : transfert sur le nœud local, arrêt brutal puis reprise, envois simultanés |
| `tests/test_workflow_server.py` | Le parcours complet par l'API, sur les quatre services réels : initialisation, enrôlement, publication, transaction jusqu'au transfert ; rejet, annulation, expiration, rôles |
| `tests/browser_support.py` | Pour les tests dans le navigateur : la pile et les applications, une personne par contexte de navigateur isolé, les gestes du wallet |
| `tests/test_wallet.py` | Le wallet dans Chromium, sur le jeu de démonstration : cinq navigateurs isolés jusqu'au transfert ; rejet, annulation, expiration ; clé ; serveur malhonnête |
| `tests/test_designer.py` | Le concepteur dans Chromium, sept personnes, en partant d'une pile vide : initialisation et ancre, invitations, schéma des workflows (boutons et glisser-déposer), approbation, application dans le wallet ; nouvelle version ; refus ; serveur malhonnête |
| `tests/test_schemas.py` | Schémas JSON contre les vecteurs ; accord entre les schémas et le lecteur d'objets Java |
| `tests/test_vectors_reproducible.py` | Les fichiers de vecteurs sont ceux que les producteurs écrivent |
| `run_local.py` | La commande du lancement local : `start`, `status`, `stop`, `anchor`, `fund`, `balance`, `reset` ; elle ne fait qu'analyser la ligne de commande et afficher |
| `localrun/layout.py` | Dossier des données, ports, postes, état (`state.json`) et secrets (`secrets.json`) d'une installation locale |
| `localrun/processes.py` | Processus détachés : lancer, savoir s'ils tournent (numéro **et** instant de démarrage), attendre qu'ils répondent, arrêter |
| `localrun/launcher.py` | L'ordre de lancement, l'environnement de chaque service, la mise en place du jeu de démonstration, l'ancre, l'arrêt, l'état |
| `localrun/serve_app.py` | Le processus qui sert une application construite sur le port d'un poste |
| `install.sh` | Installe l'outillage dans l'espace de l'utilisateur (JDK, Foundry, Angular CLI, environnement Python, Chromium, dépendances Angular) |
| `fresh-install/Dockerfile`, `run.sh`, `check.sh` | La procédure d'installation rejouée sur un poste vierge, joué par un conteneur : prérequis, `install.sh`, trois suites, version locale |
| `tests/test_run_local.py` | La commande de lancement, appelée comme depuis un terminal : jeu de démonstration et scénario dans Chromium, secrets de chaque processus, arrêt et reprise, service tué puis relancé, port pris, `reset`, mise en service à l'écran avec l'ancre |
| `requirements.txt`, `pytest.ini` | Dépendances et réglages de pytest |

Le lancement local (`localrun`) reprend de `proof` la construction des jars et des applications, le jeu de démonstration et le serveur de fichiers ; il n'en reprend pas les secrets de test : les siens sont tirés au hasard à la première utilisation. `proof` lance des processus le temps d'un test, sur des ports libres ; `localrun` lance des processus qui survivent à la commande, sur les ports de la version locale.

## 5. Trois implémentations, un même découpage

Le protocole est codé trois fois, volontairement. Pour retrouver la même notion d'un langage à l'autre :

| Notion | Java (`custody-protocol`) | TypeScript (`shared/crypto`) | Python (`tools/custody`) |
|---|---|---|---|
| JSON strict | `StrictJson.parse` | `parseStrictJson` | `strictjson.loads` |
| Base64url | `Base64Url` | `encodeBase64Url`, `decodeBase64Url` | `b64.encode`, `b64.decode` |
| Lire une enveloppe | `EnvelopeCodec.parse` | `parseEnvelope` | `envelope.parse` |
| Vérifier | `EnvelopeVerifier.verify` | `verifyEnvelope` | `envelope.verify` |
| Lire et vérifier | `EnvelopeVerifier.open` | `openEnvelope` | `envelope.open_envelope` |
| Signer | `ProofTool.sign` (tests seulement) | `signEnvelope`, `Signer` | `envelope.sign` |
| Identifiant de clé | `KeyEntry.kid` | `kidOf` | `envelope.kid_of` |
| Fichier de clé | — (les serveurs n'en lisent pas) | `createKeyFile`, `openKeyFile` | `keyfile.create`, `keyfile.open_keyfile` |
| Refus | `ProtocolException` + `ErrorCode` | `ProtocolError` | `ProtocolError` |

Les contrôles sont écrits dans le même ordre dans les trois fichiers, sous les mêmes titres d'étape ; cet ordre est celui de `PROTOCOL.md`, section 5.3.

Ce qui n'est codé **qu'une fois**, en Java : la forme des objets (`ObjectReader`) et les règles (`custody-rules`). Seuls les serveurs les appliquent. L'outillage Python sait construire et signer tous les objets (`custody/objects.py`), ce qui lui permet de fabriquer les vecteurs ; il ne contient aucune règle. Les types TypeScript des objets sont dans `protocol/objects.ts`.

## 6. Tests

| Où | Commande | Ce qui tourne |
|---|---|---|
| `backend/` | `./mvnw verify` | Vecteurs du protocole et des règles, HSM simulé, passerelle (base embarquée, nœud anvil, HSM de test), serveur de workflows (base embarquée, passerelle de test), règle de cloisonnement |
| `frontend/` | `ng test --watch=false` | Vecteurs sous Node, montants, vérification des objets reçus, libellés, document de travail, cadre des deux applications |
| racine | `pytest tools` | Vecteurs en Python et dans Chromium, schémas, preuves croisées, fichiers de vecteurs à jour ; puis les services lancés comme de vrais processus : HSM simulé, passerelle, parcours complet par le serveur de workflows ; enfin les deux applications dans Chromium, une personne par navigateur isolé |

`pytest tools` compile lui-même l'outil Java, la page de preuve, les jars des trois serveurs et les deux applications (`ng build`) : il n'a pas besoin d'une construction préalable, seulement de `source ./env.sh`.

Un test qui a besoin d'un outil absent (anvil, Chromium) **échoue** avec un message qui dit quoi faire ; il n'est pas sauté en silence.

Les tests dans le navigateur n'ont aucun crochet dans les applications : ils cliquent, saisissent et lisent l'écran. Pour jouer un serveur de workflows malhonnête, ils réécrivent ses réponses à l'entrée du navigateur (`page.route`) ; le code des applications n'en sait rien. Les tests de `test_designer.py` se suivent : chacun part de l'état laissé par le précédent, comme les étapes d'une mise en service.

## 7. Conventions

- **Langues** : code et identifiants en anglais ; commentaires de code, documentation et messages d'erreur en français ; interface en français.
- **Documentation** : tout code est documenté ici (`docs/`), en plus des commentaires. Un lot qui ajoute un composant, un flux ou un module met à jour `ARCHITECTURE.md`, `FLUX.md` et `CODE.md` ; un écart par rapport au plan se note dans `DECISIONS.md`.
- **Schémas** : en Mermaid dans le Markdown (rendu par GitHub).
- **Commentaires** : ils disent pourquoi le code est ainsi, pas ce que fait la ligne.
- **Refus** : une cause, un code. Un nouveau contrôle apporte son code, sa ligne dans `PROTOCOL.md` et au moins un vecteur.
- **Chemin de signature** : pas de mode « à blanc », pas de contournement, pas de crochet de test dans le code de production.
- **Versions** : une version ou un nom d'API n'est écrit comme acquis qu'après un essai ; le résultat va dans `DECISIONS.md`.

## 8. Faire évoluer le protocole

`docs/PROTOCOL.md` fait foi. Dans tous les cas : modifier d'abord le texte, puis les vecteurs, puis le code.

**Enveloppe, JSON strict, fichier de clé** (trois implémentations) :

1. Modifier `docs/PROTOCOL.md`.
2. Ajouter le cas dans le producteur concerné (`tools/vectorgen/envelopes.py`, `strict_json.py` ou `keyfiles.py`), puis régénérer : `python tools/gen_vectors.py`. Le producteur vérifie que l'implémentation Python rend déjà le résultat annoncé.
3. Lancer les trois suites : le vecteur doit donner le même résultat en Java, en TypeScript et en Python. S'il ne le donne pas, le texte tranche.

**Forme d'un objet** (champ ajouté, borne modifiée) :

1. Modifier `docs/PROTOCOL.md` (section 6) et le schéma dans `protocol/schemas/`.
2. Modifier `ObjectReader` et le type Java ; le constructeur Python dans `custody/objects.py` ; le type TypeScript dans `protocol/objects.ts`.
3. Ajouter les cas dans `tools/vectorgen/object_forms.py` et régénérer. `test_schemas.py` vérifie que le schéma et le lecteur Java disent la même chose.

**Règle** (ajoutée ou modifiée) :

1. Modifier `docs/PROTOCOL.md` (section 7) : la règle, sa place dans l'ordre, son code.
2. Ajouter le code à `ErrorCode` et la règle à `ConfigRules`, `ConfigChain` ou `TransactionRules`.
3. Ajouter au moins un vecteur qui l'enfreint, et elle seule, dans `tools/vectorgen/config_chains.py` ou `transactions.py`, puis régénérer. Le résultat attendu s'écrit d'après le texte, pas d'après le code.
4. `RuleCoverageTest` échoue tant qu'un code n'est atteint par aucun test.

**Nouveau type d'objet** : son schéma, son type dans les trois langages, sa branche dans `ObjectReader` ; `test_schemas.py` exige un vecteur valide par type décrit.

Après toute régénération, `test_vectors_reproducible.py` vérifie que les fichiers du dépôt sont bien ceux que les producteurs écrivent.
