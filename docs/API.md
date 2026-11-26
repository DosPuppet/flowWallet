# Interfaces HTTP

État au lot 3 (26/11/2026). Ce document décrit les interfaces HTTP des serveurs, au fur et à mesure qu'elles existent. Les échanges dans leur ensemble sont dans `FLUX.md`.

| Serveur | Préfixe | Appelé par | État |
|---|---|---|---|
| HSM simulé | `/hsm/v1` | La passerelle de signature, et elle seule | **En place (lot 2)** |
| Passerelle de signature | `/gateway/v1` | Le serveur de workflows ; les deux applications, en lecture | **En place (lot 3)** |
| Serveur de workflows | `/api` | Les deux applications | Point d'état seulement ; lot 4 |

Chaque serveur expose `GET <préfixe>/status`, qui répond `{"service":"<nom>","status":"UP"}` sans rien dire d'autre.

## 1. HSM simulé — `/hsm/v1`

Écoute : `127.0.0.1:8083`. Trois opérations, et aucune autre : créer une clé, lire une clé publique, signer un condensat. Il n'existe ni liste, ni export, ni import, ni suppression de clé.

Le HSM ne juge pas ce qu'il signe : celui qui détient le jeton peut faire signer n'importe quel condensat par n'importe quelle clé. C'est la passerelle qui vérifie tout avant de l'appeler.

### 1.1 Accès

Toute requête porte l'en-tête :

```
Authorization: Bearer <jeton>
```

- Le refus est la règle : tout chemin autre que `GET /hsm/v1/status`, même inconnu, exige le jeton.
- Le jeton n'est accepté que dans cet en-tête : ni paramètre d'adresse, ni corps de requête.
- Sans jeton, ou avec un autre : `401`, corps `{"error":"HSM_UNAUTHORIZED"}`, et une ligne au journal.

### 1.2 Écriture des octets

Clé publique, condensat et signature voyagent en **hexadécimal minuscule, sans préfixe `0x`**. Les corps sont en JSON ; un champ inconnu dans une requête la fait refuser.

### 1.3 Opérations

**Créer une clé** — `POST /hsm/v1/keys` (corps vide)

```
201
{"keyRef":"ref-3f9a1c0e5b7d4a2e8c6f0b1d2e3a4c5f"}
```

La référence est opaque : `ref-` suivi de 32 chiffres hexadécimaux tirés au hasard. C'est elle que la configuration inscrit dans `keyRef` d'un compte. La clé est une clé secp256k1 ; elle est écrite chiffrée sur le disque avant que la réponse ne parte.

**Lire une clé publique** — `GET /hsm/v1/keys/{keyRef}/public`

```
200
{"keyRef":"key-3f9a…","publicKey":"04a1b2…"}
```

`publicKey` : le point non compressé, 65 octets (`04 || X || Y`), soit 130 chiffres. L'adresse Ethereum du compte s'en déduit (`SignatureAssembler.addressOf` dans `chain-evm`).

**Signer un condensat** — `POST /hsm/v1/keys/{keyRef}/sign`

```
{"digest":"f8d54319cb80fd74a670142d9834ce16ffc26b37388df709533003014bd5a6b7"}

200
{"signature":"097a9b99…aaad258a"}
```

- `digest` : exactement 32 octets (64 chiffres).
- `signature` : la signature ECDSA brute, 64 octets, `r || s`.
- La signature est déterministe (RFC 6979) : le même condensat signé par la même clé donne la même signature.
- `s` est rendu tel quel, en forme haute ou basse, et sans indice de récupération : ce sont des notions d'Ethereum, que la passerelle ajoute (`FLUX.md`, flux 3).

### 1.4 Refus

| Statut | Corps | Cause |
|---|---|---|
| 401 | `{"error":"HSM_UNAUTHORIZED"}` | Jeton absent ou faux |
| 404 | `{"error":"HSM_KEY_UNKNOWN"}` | La référence ne désigne aucune clé, ou n'a pas la forme d'une référence |
| 400 | `{"error":"HSM_DIGEST_INVALID"}` | Le condensat n'est pas fait de 64 chiffres hexadécimaux minuscules |
| 400 | `{"error":"HSM_REQUEST_INVALID"}` | Corps illisible, ou champ inconnu |
| 503 | `{"error":"HSM_UNAVAILABLE"}` | Le magasin ou le journal est en défaut : l'opération n'a pas eu lieu |
| 404, 405 | Réponse standard du serveur | Chemin ou méthode qui n'existe pas (avec le jeton) |

Du côté Java, ces refus sont une `HsmException` (`hsm-api`), dont la raison porte le même nom sans le préfixe `HSM_`.

### 1.5 Exemple

```bash
export HSM_ACCESS_TOKEN=$(openssl rand -hex 24)
export HSM_MASTER_KEY=$(openssl rand -hex 32)
java -jar backend/hsm-simulator/target/hsm-simulator-0.1.0-SNAPSHOT.jar &

AUTH="Authorization: Bearer $HSM_ACCESS_TOKEN"
curl -s -X POST -H "$AUTH" http://127.0.0.1:8083/hsm/v1/keys
curl -s -H "$AUTH" http://127.0.0.1:8083/hsm/v1/keys/<keyRef>/public
curl -s -X POST -H "$AUTH" -H "Content-Type: application/json" \
     -d '{"digest":"f8d54319cb80fd74a670142d9834ce16ffc26b37388df709533003014bd5a6b7"}' \
     http://127.0.0.1:8083/hsm/v1/keys/<keyRef>/sign
```

### 1.6 Ce que le HSM écrit

Dans son dossier de données (`var/hsm` par défaut) :

**`keystore.json`** — le magasin de clés, réécrit d'un coup à chaque création de clé :

```json
{
  "v" : 1,
  "check" : "…",
  "keys" : {
    "key-3f9a…" : {
      "createdAt" : "2026-11-26T10:00:00Z",
      "publicKey" : "04a1b2…",
      "iv" : "…",
      "ciphertext" : "…"
    }
  }
}
```

Chaque clé privée (32 octets) est chiffrée à part en AES-256-GCM sous la clé maîtresse, avec un vecteur d'initialisation de 12 octets tiré au hasard ; `ciphertext` porte la clé chiffrée suivie de l'étiquette de 16 octets. La référence et la clé publique sont liées au chiffré (données associées `<keyRef>:<publicKey>`) : deux entrées ne peuvent pas être échangées. `check` est une marque chiffrée sous la même clé, qui fait reconnaître une mauvaise clé maîtresse même quand le magasin est vide.

**`journal.jsonl`** — le journal, une ligne JSON par opération :

```json
{"seq":4,"time":"2026-11-26T10:00:03Z","event":"DIGEST_SIGNED","keyRef":"key-3f9a…","digest":"f8d5…a6b7","prev":"9c1e…"}
```

| Champ | Contenu |
|---|---|
| `seq` | Numéro de la ligne, à partir de 1 |
| `time` | Instant de l'opération |
| `event` | `STARTED`, `KEY_CREATED`, `PUBLIC_KEY_READ`, `DIGEST_SIGNED`, `REFUSED_UNAUTHORIZED`, `REFUSED_KEY_UNKNOWN`, `REFUSED_DIGEST_INVALID`, `REFUSED_REQUEST_INVALID` |
| `keyRef` | Clé concernée, s'il y en a une |
| `digest` | Condensat signé, pour `DIGEST_SIGNED` |
| `detail` | Précision : clé publique créée, méthode et chemin d'un appel refusé |
| `prev` | SHA-256 de la ligne précédente ; 64 zéros pour la première |

La ligne est écrite et forcée sur le disque **avant** que l'opération ne rende son résultat : pas de signature sans trace. Le journal ne contient ni clé privée ni jeton.

Au démarrage, le HSM relit le magasin (chaque clé doit se déchiffrer et redonner sa clé publique) et le journal (la chaîne doit être intacte). Il ne démarre pas si l'un des deux est altéré, ni si l'un de ses deux secrets manque.

## 2. Passerelle de signature — `/gateway/v1`

Écoute : `127.0.0.1:8082`. C'est le seul service qui parle au HSM et au réseau blockchain. Elle reçoit des objets signés, les revérifie tous, et n'exécute que ce qu'ils autorisent.

### 2.1 Accès

| Lecture publique (sans jeton) | Usage |
|---|---|
| `GET /gateway/v1/status` | Point d'état |
| `GET /gateway/v1/config/head` | La version de configuration que la passerelle tient pour courante |
| `GET /gateway/v1/config-versions` | Toute la chaîne, avec les approbations |

Ces trois lectures sont ouvertes aux deux applications web (origines réglées par `gateway.allowed-origins`) : elles y lisent la configuration courante sans passer par le serveur de workflows, qui ne peut donc pas les maintenir sur une ancienne version.

Tout le reste exige `Authorization: Bearer <jeton>`, le jeton que détient le serveur de workflows. Sans lui : `401`, `{"error":"GW_UNAUTHORIZED"}`, et une ligne au journal. Ce jeton permet de présenter des objets signés ; il ne permet de fabriquer aucune autorisation.

### 2.2 Écriture des requêtes

Les corps sont en JSON, lus strictement : clé en double, membre inconnu ou nombre flottant font refuser la requête (`400 GW_REQUEST_INVALID`). Une requête de plus de 4 Mio est refusée (`413 GW_REQUEST_TOO_LARGE`).

Une enveloppe signée voyage en **base64url de ses octets exacts**, comme dans les vecteurs de test : la passerelle vérifie et garde ce qui a été signé, pas une réécriture.

### 2.3 Configuration

**Publier une version** — `POST /gateway/v1/config-versions`

```json
{"config": "<enveloppe custody.config>", "approvals": ["<enveloppe custody.config-approval>", "…"]}
```

```
200
{"seq": 1, "hash": "a778…1138"}
```

- Si la chaîne est vide, la version doit être la version initiale et son empreinte doit être l'ancre (`gateway.anchor`). Les approbations sont alors ignorées.
- Sinon elle doit suivre la version courante et porter ses approbations (`PROTOCOL.md`, sections 7.1 et 7.2).
- La passerelle ajoute un contrôle : l'adresse de chaque compte est celle de la clé que `keyRef` désigne dans le HSM (`GW_ACCOUNT_KEY_MISMATCH`, `GW_HSM_KEY_UNKNOWN`).
- Présenter une version déjà dans la chaîne est sans effet et rend `200`.
- Refus : `422` avec un code `ENV_*`, `OBJ_*`, `CFG_*` ou `GW_*`.

**Lire la version courante** — `GET /gateway/v1/config/head`

```
200
{"seq": 1, "hash": "a778…1138", "envelope": "<enveloppe custody.config>", "approvals": ["…"]}
```

`404 GW_NOT_INITIALIZED` tant que la version initiale n'a pas été reçue.

**Lire la chaîne** — `GET /gateway/v1/config-versions` rend `{"anchor": "…", "versions": [ … ]}`, chaque version sous la forme ci-dessus : de quoi revérifier soi-même toute la chaîne depuis l'ancre.

### 2.4 Clés et soldes

**Créer une clé dans le HSM** — `POST /gateway/v1/keys` (corps vide)

```
200
{"keyRef": "key-3f9a…", "publicKey": "04a1b2…", "address": "0x8ea6…0bc7"}
```

La référence et l'adresse sont ce que les administrateurs inscrivent dans un compte de la configuration. Une clé créée ne sert à rien tant qu'une version approuvée ne la cite pas.

**Lire un solde** — `GET /gateway/v1/accounts/{adresse}/balance?network={réseau}` rend `{"address","network","balanceWei"}`. `422 GW_NETWORK_NOT_CONFIGURED` si aucun point d'accès n'est réglé pour ce réseau.

### 2.5 Exécutions

**Présenter un dossier d'autorisation** — `POST /gateway/v1/executions`

```json
{
  "intent": "<enveloppe custody.intent>",
  "validations": ["<enveloppe custody.validation>", "…"],
  "sendOrder": "<enveloppe custody.send-order>"
}
```

```
200
{"intentHash": "30f1…506f", "state": "BROADCAST", "code": null, "address": "0x8ea6…", "chainId": 31337,
 "nonce": "0", "attempts": 1, "txHash": "0x…", "confirmedTxHash": null}
```

La passerelle applique les contrôles 0 à 13 du plan (`FLUX.md`, flux 7) et mène l'exécution aussi loin que possible avant de répondre.

| Réponse | Sens |
|---|---|
| `200` avec un état | Une exécution existe pour cette intention ; voir les états ci-dessous |
| `422` avec `ENV_*`, `OBJ_*` ou `TX_*` | Le dossier enfreint une règle : rien n'est enregistré |
| `422 GW_FEE_ABOVE_CAP`, `GW_INSUFFICIENT_BALANCE`, `GW_CHAIN_MISMATCH`, `GW_NETWORK_NOT_CONFIGURED` | Refus avant toute réservation : le même dossier pourra être représenté |
| `409 GW_EXECUTION_PENDING` | Une autre exécution occupe ce compte : représenter le dossier plus tard |
| `409 GW_NOT_INITIALIZED` | La passerelle n'a pas encore de configuration |
| `503 GW_NODE_UNAVAILABLE` | Le nœud ne répond pas ; rien n'est enregistré |

Présenter une seconde fois le dossier d'une intention déjà connue rend l'exécution enregistrée, sans rien rejuger et sans second transfert.

| État | Sens |
|---|---|
| `RESERVED` | Nonce réservé, transaction non signée enregistrée ; le HSM n'a pas encore répondu |
| `SIGNED` | Transaction signée enregistrée ; pas encore diffusée |
| `BROADCAST` | Acceptée par le nœud ; pas encore minée |
| `CONFIRMED` | Minée avec succès ; `confirmedTxHash` dit laquelle |
| `FAILED` | Minée, mais en échec (`code` = `GW_TRANSACTION_REVERTED`) |
| `ABORTED` | Abandonnée avant d'atteindre la chaîne ; `code` dit pourquoi (`GW_SIGNATURE_MISMATCH`, `GW_HSM_KEY_UNKNOWN`, `GW_BROADCAST_REFUSED`). Le nonce n'a pas été consommé ; l'intention, elle, ne s'exécutera plus |

Les trois premiers états occupent le compte. La passerelle les fait avancer d'elle-même, à intervalles réguliers et à chaque démarrage : c'est ainsi qu'une exécution interrompue par un arrêt brutal reprend.

**Suivre une exécution** — `GET /gateway/v1/executions/{empreinte de l'intention}` : même réponse ; `404 GW_EXECUTION_UNKNOWN`.

**Remplacer une transaction bloquée** — `POST /gateway/v1/executions/{empreinte}/replacement` (corps vide). Pour une exécution `BROADCAST` : même nonce, même destinataire, même montant, frais relevés d'un huitième au moins, toujours sous les plafonds de la configuration courante. `attempts` augmente et `txHash` change ; quelle que soit la transaction minée, une seule l'est. `409 GW_NOT_REPLACEABLE` si l'exécution n'est pas en attente de confirmation ; `422 GW_FEE_ABOVE_CAP` si les plafonds ne le permettent pas.

### 2.6 Journal

`GET /gateway/v1/journal?after={numéro}` rend les lignes du journal de numéro supérieur :

```json
[{"id": 7, "at": "2026-11-26T13:00:01Z", "event": "DOSSIER", "code": "TX_QUORUM_NOT_MET", "subject": "30f1…506f", "detail": "étape 2"}]
```

| `event` | Ce qui a été tenté |
|---|---|
| `ACCES` | Appel sans jeton |
| `PUBLICATION` | Publication d'une version de configuration |
| `CLE` | Création d'une clé dans le HSM |
| `DOSSIER` | Présentation d'un dossier (contrôles 0 à 10) |
| `SIGNATURE` | Signature par le HSM (contrôle 11) |
| `BROADCAST` | Diffusion (contrôle 12) |
| `CONFIRMATION` | Reçu du nœud |
| `ABANDON` | Exécution abandonnée |
| `REMPLACEMENT` | Remplacement d'une transaction bloquée |

`code` vaut `OK` ou le code du refus : chaque issue a le sien.

### 2.7 Codes propres à la passerelle

| Code | Cause |
|---|---|
| `GW_UNAUTHORIZED` | Jeton absent ou faux |
| `GW_REQUEST_INVALID`, `GW_REQUEST_TOO_LARGE` | Requête mal formée, ou trop grande |
| `GW_NOT_INITIALIZED` | Pas encore de version initiale |
| `GW_ACCOUNT_KEY_MISMATCH` | L'adresse d'un compte n'est pas celle de sa clé dans le HSM |
| `GW_HSM_KEY_UNKNOWN` | Le HSM ne connaît pas la clé d'un compte |
| `GW_HSM_UNAVAILABLE` | Le HSM ne répond pas, ou refuse le jeton |
| `GW_NETWORK_NOT_CONFIGURED` | Aucun point d'accès réglé pour ce réseau |
| `GW_CHAIN_MISMATCH` | Le point d'accès n'est pas sur la chaîne que dit la configuration |
| `GW_NODE_UNAVAILABLE` | Le nœud ne répond pas |
| `GW_FEE_ABOVE_CAP` | Les frais du moment dépassent les plafonds |
| `GW_INSUFFICIENT_BALANCE` | Le solde ne couvre pas le montant et les frais |
| `GW_EXECUTION_PENDING` | Une exécution occupe déjà le compte |
| `GW_EXECUTION_UNKNOWN` | Aucune exécution pour cette intention |
| `GW_SIGNATURE_MISMATCH` | La signature rendue par le HSM n'est pas celle du compte |
| `GW_BROADCAST_REFUSED` | Le nœud a refusé la transaction |
| `GW_TRANSACTION_REVERTED` | La transaction a été minée et a échoué |
| `GW_NOT_REPLACEABLE` | Rien à remplacer |

### 2.8 Réglages

| Réglage (variable d'environnement) | Rôle | Défaut |
|---|---|---|
| `gateway.anchor` (`GATEWAY_ANCHOR`) | Empreinte de la version initiale : l'ancre de confiance | Aucun : obligatoire |
| `gateway.access-token` (`GATEWAY_ACCESS_TOKEN`) | Jeton que présente le serveur de workflows | Aucun : obligatoire |
| `gateway.hsm.access-token` (`GATEWAY_HSM_ACCESS_TOKEN`) | Jeton d'accès au HSM | Aucun : obligatoire |
| `gateway.hsm.url` | Adresse du HSM | `http://127.0.0.1:8083` |
| `gateway.networks.<réseau>.rpc-url` | Point d'accès JSON-RPC d'un réseau de la configuration | `local` : `http://127.0.0.1:8545` |
| `gateway.priority-fee-wei` | Pourboire proposé, en wei par unité de gaz | 1 gwei |
| `gateway.allowed-origins` | Origines web admises aux lectures publiques | Les deux applications locales |
| `flowwallet.database.data-dir` (`FLOWWALLET_DATABASE_DATA_DIR`) | Dossier de la base PostgreSQL embarquée | `var/gateway/pg` |
