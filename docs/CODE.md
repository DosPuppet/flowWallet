# Architecture du code

État au lot 0 (26/11/2026). Ce document dit où se trouve chaque chose dans le dépôt, comment les modules dépendent les uns des autres et quelles conventions suit le code. Les composants vus de l'extérieur sont dans `ARCHITECTURE.md`.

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
  backend/                Java : un projet Maven à sept modules, avec wrapper
  frontend/               TypeScript : un espace de travail Angular à trois projets
  tools/                  Python : implémentation indépendante, vecteurs, tests croisés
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
    CE -.->|"tests"| CP
    CE -.->|"tests"| HA
```

Règles de dépendance :

- `workflow-server` ne dépend ni de `hsm-api`, ni de `chain-evm`, ni de web3j, même indirectement. La règle `bannedDependencies` du plugin enforcer fait échouer la construction dans le cas contraire (`workflow-server/pom.xml`).
- web3j n'apparaît que dans `chain-evm`.
- `custody-protocol` n'a aucune dépendance en production : la vérification n'utilise que le JDK.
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

Tests : `StrictJsonVectorsTest`, `EnvelopeVectorsTest` (vecteurs communs), `JoseCrossCheckTest` (contre-vérification par Nimbus), `ProofTool` (outil en ligne de commande appelé par les tests Python ; il sait signer, et pour cette raison reste dans les sources de test).

**`custody-rules`** — paquet `io.flowwallet.custody.rules`. Vide au lot 0.

**`hsm-api`** — paquet `io.flowwallet.hsm.api`

| Classe | Rôle |
|---|---|
| `HsmClient` | Contrat du HSM : `createKey`, `publicKey`, `signDigest` |

**`chain-evm`** — paquet `io.flowwallet.chain.evm`

| Classe | Rôle |
|---|---|
| `Eip1559Transfer` | Les champs d'un transfert d'ETH, contrôlés à la construction |
| `UnsignedTransaction` | Transaction construite ; octets à signer et condensat |
| `SignatureAssembler` | Assemble une signature brute venue du HSM : forme basse de `s`, indice de récupération, contrôle de l'adresse ; adresse d'une clé publique |
| `SignedTransaction` | Octets signés, identifiant de la transaction |
| `EvmRpc` | Accès JSON-RPC : réseau, nonce, solde, frais de base, diffusion, reçu |

Tests : `Eip1559VectorsTest` (référence eth-account) ; `LocalNodeTransferIT` (nœud anvil réel, lancé par `AnvilNode`, signature par `InMemoryHsm`). Les tests `*IT` tournent à la phase `verify` (plugin failsafe).

**`hsm-simulator`**, **`signing-gateway`**, **`workflow-server`** — paquets `io.flowwallet.hsm.simulator`, `io.flowwallet.gateway`, `io.flowwallet.workflow`

| Classe | Rôle |
|---|---|
| `…Application` | Point d'entrée Spring Boot |
| `StatusController` | `GET <préfixe>/status` |
| `…ApplicationTest` | Le service démarre sur un port libre et répond |

Réglages : `src/main/resources/application.properties` (adresse d'écoute `127.0.0.1`, port).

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
| `protocol/objects.ts` | Types des contenus signés ; `newObjectId`, `encodeContent` |
| `ui/browser-support-panel.ts` | Composant `fw-browser-support` |

Le dossier `crypto` ne dépend pas d'Angular : c'est ce qui permet de l'empaqueter seul dans la page de preuve.

### 3.2 Applications — `projects/wallet/src/app`, `projects/designer/src/app`

| Fichier | Rôle |
|---|---|
| `app.ts`, `app.html`, `app.css` | Cadre : bandeau et zone des pages |
| `app.config.ts` | Fournisseurs : routeur, langue française |
| `app.routes.ts` | Pages |
| `home/home.ts` | Page d'accueil du socle |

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
| `gen_vectors.py` | Producteur des vecteurs de `protocol/vectors/` |
| `proof/java_tool.py` | Compile et appelle `ProofTool` (Java) |
| `proof/chromium.py` | Construit, sert et pilote la page de preuve (Playwright) |
| `tests/conftest.py` | Fixtures : vecteurs, outil Java, Chromium |
| `tests/test_vectors_python.py` | Vecteurs communs rejoués en Python |
| `tests/test_proof_browser.py` | Vecteurs communs rejoués dans Chromium |
| `tests/test_proof_cross.py` | Preuves croisées sur signatures fraîches |
| `tests/test_schemas.py` | Schémas JSON contre les vecteurs |
| `requirements.txt`, `pytest.ini` | Dépendances et réglages de pytest |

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

## 6. Tests

| Où | Commande | Ce qui tourne |
|---|---|---|
| `backend/` | `./mvnw verify` | Tests unitaires, vecteurs, démarrage des trois serveurs, transfert sur un nœud anvil, règle de cloisonnement |
| `frontend/` | `ng test --watch=false` | Vecteurs sous Node, composants des deux applications |
| racine | `pytest tools` | Vecteurs en Python et dans Chromium, schémas, preuves croisées |

`pytest tools` compile lui-même l'outil Java et la page de preuve : il n'a pas besoin d'une construction préalable, seulement de `source ./env.sh`.

Un test qui a besoin d'un outil absent (anvil, Chromium) **échoue** avec un message qui dit quoi faire ; il n'est pas sauté en silence.

## 7. Conventions

- **Langues** : code et identifiants en anglais ; commentaires de code, documentation et messages d'erreur en français ; interface en français.
- **Documentation** : tout code est documenté ici (`docs/`), en plus des commentaires. Un lot qui ajoute un composant, un flux ou un module met à jour `ARCHITECTURE.md`, `FLUX.md` et `CODE.md` ; un écart par rapport au plan se note dans `DECISIONS.md`.
- **Schémas** : en Mermaid dans le Markdown (rendu par GitHub).
- **Commentaires** : ils disent pourquoi le code est ainsi, pas ce que fait la ligne.
- **Refus** : une cause, un code. Un nouveau contrôle apporte son code, sa ligne dans `PROTOCOL.md` et au moins un vecteur.
- **Chemin de signature** : pas de mode « à blanc », pas de contournement, pas de crochet de test dans le code de production.
- **Versions** : une version ou un nom d'API n'est écrit comme acquis qu'après un essai ; le résultat va dans `DECISIONS.md`.

## 8. Faire évoluer le protocole

Pour ajouter un cas de test, un champ ou un type d'objet :

1. Modifier `docs/PROTOCOL.md` et, s'il y a lieu, le schéma dans `protocol/schemas/`.
2. Ajouter le cas dans `tools/gen_vectors.py`, puis régénérer : `python tools/gen_vectors.py`. Le producteur vérifie que l'implémentation Python rend déjà le résultat annoncé.
3. Lancer les trois suites de tests : le nouveau vecteur doit donner le même résultat en Java, en TypeScript et en Python. S'il ne le donne pas, c'est le texte de `PROTOCOL.md` qui tranche.
4. Pour un nouveau type d'objet : ajouter son type TypeScript dans `protocol/objects.ts` et son constructeur Python dans `custody/objects.py` ; `test_schemas.py` exige un vecteur valide par type décrit.
