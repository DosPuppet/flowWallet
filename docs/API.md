# Interfaces HTTP

État au lot 2 (26/11/2026). Ce document décrit les interfaces HTTP des serveurs, au fur et à mesure qu'elles existent. Les échanges dans leur ensemble sont dans `FLUX.md`.

| Serveur | Préfixe | Appelé par | État |
|---|---|---|---|
| HSM simulé | `/hsm/v1` | La passerelle de signature, et elle seule | **En place (lot 2)** |
| Passerelle de signature | `/gateway/v1` | Le serveur de workflows ; les deux applications, en lecture | Point d'état seulement ; lot 3 |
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
