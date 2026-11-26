# Protocole des objets signés

Version 1 du format — rédigée au lot 0 (26/11/2026), complétée au lot 1 (26/11/2026).

Ce document décrit les objets qui font autorité dans le prototype : qui les signe, comment ils sont écrits, comment on les vérifie et comment ils se citent. Il sert de cahier des charges : une équipe doit pouvoir écrire une quatrième implémentation à partir de ce texte, des schémas de `protocol/schemas/` et des vecteurs de `protocol/vectors/`.

Trois implémentations existent et donnent les mêmes résultats sur les mêmes vecteurs :

| Langage | Emplacement | Rôle |
|---|---|---|
| Java | `backend/custody-protocol` | Vérification par les serveurs (JDK seul) |
| TypeScript | `frontend/projects/shared/src/lib/crypto` | Signature et vérification dans le navigateur (WebCrypto seul) |
| Python | `tools/custody` | Outillage, vecteurs de test, jeu de démonstration |

État de la mise en œuvre :

- sections 1 à 5 et 8 (enveloppe, JSON strict, fichier de clé) : codées dans les trois langages, prouvées au lot 0 ;
- section 6 (forme des objets) et section 7 (règles) : codées en Java au lot 1, dans `backend/custody-protocol` (paquet `objects`) et `backend/custody-rules`. Elles ne sont codées qu'une fois, parce que seuls les serveurs les appliquent ; leurs vecteurs de test sont construits par l'outillage Python, qui est indépendant de ce code.

## 1. Principes

1. **Tout objet qui fait autorité est signé dans le navigateur** de la personne qui en répond. Les serveurs vérifient ; ils ne signent jamais d'objet du protocole.
2. **Les octets signés font foi.** La signature porte sur les octets exacts du contenu. Il n'existe pas de forme canonique : personne ne réécrit un contenu avant de le vérifier, de le stocker ou de l'afficher.
3. **Un objet, un signataire.** Chaque contenu dit son type, son signataire et porte un identifiant aléatoire. Toutes les clés inscrites pour le signataire doivent avoir signé, et aucune autre.
4. **Un objet en cite un autre par l'empreinte de son contenu**, jamais par sa signature.
5. **Lecture stricte.** Ce qui n'est pas exactement attendu est refusé, avec un code propre à la cause.
6. **Moyens natifs.** La vérification n'utilise que le JDK en Java et `crypto.subtle` dans le navigateur. Une bibliothèque JOSE ne sert qu'à contre-vérifier dans les tests.

## 2. Conventions

| Donnée | Écriture |
|---|---|
| Octets (clés publiques, signatures, sels, contenus) | base64url (RFC 4648 §5), sans remplissage `=` |
| Empreintes et identifiants de clé | SHA-256 en hexadécimal minuscule, 64 caractères |
| Dates | Entier : secondes depuis le 1er janvier 1970 (UTC) |
| Montants | Chaîne décimale en wei, sans zéro en tête ; jamais de nombre |
| Adresses Ethereum | `0x` suivi de 40 chiffres hexadécimaux **minuscules** |
| Identifiants de personne, groupe, réseau, compte, workflow | `[a-z0-9][a-z0-9._-]{0,63}` |
| Identifiant d'objet (`id`) | 16 octets aléatoires en base64url (22 caractères) |

**Base64url strict.** Un texte est refusé s'il contient un caractère hors de l'alphabet `A-Z a-z 0-9 - _`, un remplissage `=`, s'il a une longueur impossible (reste 1 modulo 4) ou si ses bits de fin ne sont pas nuls. Deux textes différents ne décodent donc jamais vers les mêmes octets. Mise en œuvre simple : décoder, réencoder, comparer.

**Adresses en minuscules.** Le navigateur n'embarque aucune bibliothèque Ethereum et ne peut donc pas contrôler une somme EIP-55. Une seule écriture est admise, ce qui évite qu'une même adresse ait deux écritures signées.

## 3. JSON strict

Tous les textes JSON du protocole (enveloppe, en-tête protégé, contenu, fichier de clé) sont lus selon ce profil de la RFC 8259. Est refusé :

| Cause | Exemple |
|---|---|
| UTF-8 invalide, forme surlongue, demi-codet encodé en UTF-8 | octets `C0 AF` |
| Marque d'ordre des octets en tête | `EF BB BF {}` |
| Clé en double dans un objet, comparée après traitement des échappements | `{"a":1,"a":2}` |
| Nombre qui n'est pas un entier | `1.5`, `1.0`, `1e3` |
| Entier écrit autrement que `-?(0\|[1-9][0-9]*)`, ou `-0` | `01`, `+1`, `-0` |
| Entier hors de l'intervalle ±(2^53 − 1) | `9007199254740992` |
| Demi-codet isolé dans une chaîne | `"\ud83d"` |
| Plus de 32 tableaux et objets imbriqués | |
| Texte après la valeur, commentaire, virgule finale, guillemets simples | `{} x` |
| `NaN`, `Infinity`, `undefined`, littéral mal écrit | |
| Espace autre que espace, tabulation, saut de ligne, retour chariot | saut de page |

Sont acceptés : les espaces entre les éléments, les échappements standards (`\" \\ \/ \b \f \n \r \t \uXXXX`), les caractères non ASCII écrits tels quels ou échappés, une valeur quelconque à la racine. Deux clés qui ne diffèrent que par la normalisation Unicode sont deux clés différentes.

Pourquoi un profil : `JSON.parse` garde en silence la dernière des clés en double et ne distingue pas `1` de `1.0` ; deux lecteurs laxistes peuvent donc comprendre différemment le même texte signé. Les analyseurs de Java et de TypeScript sont écrits à la main sur le même découpage ; celui de Python est le module standard, durci par des crochets. Les 76 cas de `protocol/vectors/strict-json.json` vérifient qu'ils s'accordent.

## 4. Clés

### 4.1 Clé d'une personne

- Algorithme `ES256` : ECDSA sur la courbe P-256 avec SHA-256.
- Clé publique : point non compressé de 65 octets (`0x04 || X || Y`), en base64url (87 caractères, le premier est `B`). Une clé compressée ou un point hors de la courbe est refusé.
- Entrée de clé dans la configuration : `{"alg": "ES256", "pub": "…"}`.
- **Identifiant de clé (`kid`)** : SHA-256 des 65 octets de la clé publique, en hexadécimal.

Une personne a une liste de clés (`keys`). Aujourd'hui elle en a une. La seconde signature post-quantique (ML-DSA-65) s'ajoutera comme une deuxième entrée de cette liste et une deuxième signature de l'enveloppe, sans changer de format.

### 4.2 Clé d'un compte

La clé d'un compte Ethereum (secp256k1) vit dans le HSM. La configuration n'en porte que la référence (`keyRef`) et l'adresse. Elle ne signe aucun objet de ce protocole : elle signe le condensat de la transaction, à la demande de la passerelle (voir `docs/FLUX.md`).

## 5. Enveloppe signée

### 5.1 Format

Une enveloppe est un JWS en sérialisation JSON générale (RFC 7515 §7.2.1), restreint :

```json
{
  "payload": "eyJ0eXAiOiJjdXN0b2R5LmludGVudCIsInYiOjEsImlkIjoi…",
  "signatures": [
    {
      "protected": "eyJhbGciOiJFUzI1NiIsImtpZCI6IjkyOWRhMDc0…",
      "signature": "…86 caractères…"
    }
  ]
}
```

| Membre | Contenu |
|---|---|
| `payload` | Les octets exacts du contenu signé, en base64url |
| `signatures` | De 1 à 4 entrées : une par clé du signataire |
| `protected` | L'en-tête protégé, en base64url |
| `signature` | La signature, en base64url |

En-tête protégé, une fois décodé — exactement ces trois membres :

```json
{"alg":"ES256","kid":"929da0744e64c5068b168cdc2f3a46692c2187e68beb880c77d27f71d3c89dd8","typ":"custody.intent"}
```

| Membre | Contenu |
|---|---|
| `alg` | `ES256` |
| `kid` | Identifiant de la clé qui signe (4.1) |
| `typ` | Type de l'objet ; doit être égal au `typ` du contenu |

**Ce qui est signé** : les octets ASCII de `protected || "." || payload`, tous deux en base64url, comme dans tout JWS. La signature ES256 est au format brut `r || s`, 64 octets (et non DER).

Restrictions par rapport à JWS :

- pas d'autre membre dans l'enveloppe, dans une entrée de signature ou dans l'en-tête protégé ;
- pas d'en-tête non protégé (`header`), pas de clé apportée par l'objet (`jwk`, `x5c`), pas de `crit` ;
- la sérialisation compacte et la sérialisation JSON « plate » sont refusées ;
- taille maximale de l'enveloppe : 1 048 576 octets.

Le membre `header` d'une entrée de signature est **réservé** : une signature WebAuthn (YubiKey) porte sur d'autres octets et s'accompagne de données propres, qui y prendront place. En version 1 il est refusé.

### 5.2 Champs communs à tous les contenus

```json
{"typ":"custody.intent","v":1,"id":"MlFCvp7uATsLVdqSzLxIow","signer":"bruno","iat":1795002000, …}
```

| Champ | Contenu |
|---|---|
| `typ` | Type de l'objet : `custody.` suivi d'un nom en minuscules |
| `v` | Version du format : `1` |
| `id` | Identifiant aléatoire de l'objet : son empreinte ne peut pas être devinée à l'avance |
| `signer` | Identifiant de la personne qui signe |
| `iat` | Date de création |

### 5.3 Vérification

La vérification se fait en deux temps. Les contrôles se font **dans cet ordre** ; le premier qui échoue donne son code. C'est ce qui permet aux trois implémentations de rendre le même code pour le même objet.

**Lecture** (`parse`) — sans aucune clé :

| # | Contrôle | Code de refus |
|---|---|---|
| 1 | Taille ≤ 1 048 576 octets | `ENV_TOO_LARGE` |
| 2 | JSON strict ; objet ; exactement `payload` (chaîne) et `signatures` (tableau de 1 à 4 objets ayant exactement `protected` et `signature`, deux chaînes) | `ENV_MALFORMED` |
| 3 | `payload`, puis chaque `protected` et `signature` : base64url strict | `ENV_BASE64` |
| 4 | Le contenu décodé est un objet JSON strict | `ENV_PAYLOAD_JSON` |
| 5 | Champs communs présents et bien formés (5.2) | `ENV_PAYLOAD_FIELDS` |
| 6 | Pour chaque signature, dans l'ordre : l'en-tête protégé est un objet JSON strict ayant exactement `alg`, `kid`, `typ` (chaînes), `kid` de 64 chiffres hexadécimaux minuscules | `ENV_HEADER` |
| 7 | … `alg` est un algorithme admis | `ENV_ALG` |
| 8 | … `typ` de l'en-tête égal au `typ` du contenu | `ENV_TYPE_MISMATCH` |
| 9 | Aucun `kid` ne figure deux fois | `ENV_SIG_DUPLICATE` |

**Vérification** (`verify`) — avec le type attendu et les clés inscrites pour le signataire, que l'appelant tire de la configuration :

| # | Contrôle | Code de refus |
|---|---|---|
| 10 | Le type est celui que l'appelant attend | `ENV_TYPE_UNEXPECTED` |
| 11 | Chaque clé fournie est une clé publique bien formée | `ENV_KEY_INVALID` |
| 12 | Chaque signature vient d'une clé inscrite pour le signataire | `ENV_KEY_UNKNOWN` |
| 13 | … et annonce l'algorithme de cette clé | `ENV_ALG_MISMATCH` |
| 14 | Chaque clé inscrite a signé | `ENV_KEY_MISSING` |
| 15 | Chaque signature est juste (64 octets, vérification ES256) | `ENV_SIG_INVALID` |

La clé de vérification ne vient **jamais** de l'objet lui-même : l'appelant la trouve dans la configuration, à partir de `signer`. Un objet valide dont le signataire n'a aucune clé inscrite est refusé (`ENV_KEY_UNKNOWN`).

Les règles propres à chaque type (champs, appartenance à un groupe, expiration, chaînage) viennent ensuite : sections 6 et 7.

### 5.4 Empreinte d'un objet

L'empreinte d'un objet est le **SHA-256 des octets du contenu** (les octets que `payload` encode), en hexadécimal. C'est par elle qu'un objet en cite un autre.

L'empreinte ne dépend ni de l'enveloppe ni des signatures : une signature ECDSA peut être réécrite sans la clé (`s` remplacé par `n − s`) ; si l'empreinte en dépendait, un tiers pourrait changer la référence d'un objet sans en changer le sens.

Exemple : le contenu de l'intention du jeu de vecteurs a pour empreinte `30f145afab8a15b5a1d2715711bdbe61f705f977c19dade1fffab14dfbeb506f`.

## 6. Objets

Les schémas JSON (`protocol/schemas/*.schema.json`, JSON Schema 2020-12) font foi pour la forme ; un champ inconnu est refusé. Les exemples ci-dessous viennent de `protocol/vectors/envelopes.json`.

| Type | Signataire | Rôle |
|---|---|---|
| `custody.config` | Un administrateur | Une version complète de la configuration |
| `custody.config-approval` | Un administrateur de la version précédente | Approuve une version |
| `custody.enrolment` | La personne à enrôler | Présente sa clé publique |
| `custody.login` | Un utilisateur ou un administrateur | Répond au défi de connexion |
| `custody.intent` | Un membre du groupe initiateur | Demande une transaction |
| `custody.validation` | Un membre du groupe de l'étape | Valide ou rejette une étape |
| `custody.send-order` | Un membre du groupe d'envoi | Ordonne l'envoi |
| `custody.cancellation` | Le créateur de l'intention | Annule sa transaction |

**Contrôle de la forme.** Après l'enveloppe (section 5.3), le contenu est contrôlé contre son type. Quatre refus possibles :

| Code de refus | Cause |
|---|---|
| `OBJ_UNKNOWN_TYPE` | Type bien écrit, mais inconnu |
| `OBJ_MISSING_FIELD` | Un champ obligatoire manque |
| `OBJ_FIELD_FORMAT` | Un champ n'a pas le type, le format ou la taille attendus |
| `OBJ_UNKNOWN_FIELD` | Un champ n'est pas prévu pour ce type |

Les champs sont lus dans l'ordre des tableaux ci-dessous ; les champs inconnus sont cherchés en dernier. Les bornes (longueurs, nombres d'éléments, valeurs extrêmes) sont dans les schémas. Une règle n'est pas exprimable par un schéma : les listes d'empreintes (`prev`, `validations`) sont **triées par ordre strictement croissant**, pour qu'un même ensemble n'ait qu'une écriture.

Le type attendu est contrôlé **avant** la forme : une réponse de connexion présentée comme validation est refusée pour son type (`ENV_TYPE_UNEXPECTED`), pas pour ses champs.

### 6.1 Version de configuration — `custody.config`

Un document complet par version (pas de différentiel).

| Champ | Contenu |
|---|---|
| `seq` | Numéro d'ordre : 0 pour la version initiale, puis +1 |
| `prev` | Empreinte de la version précédente ; `null` pour la version initiale |
| `adminQuorum` | Nombre d'approbations exigé pour publier la version suivante |
| `admins` | Administrateurs : `id`, `name`, `keys` |
| `users` | Utilisateurs : `id`, `name`, `keys` |
| `groups` | Groupes : `id`, `name`, `members` (identifiants d'utilisateurs) |
| `networks` | Réseaux : `id`, `name`, `chainId`, `maxFeePerGasWei`, `maxPriorityFeePerGasWei` (plafonds de frais) |
| `accounts` | Comptes : `id`, `name`, `network`, `address`, `keyRef` (référence dans le HSM), `active` |
| `workflows` | Workflows : `id`, `name`, `account`, `intentKind`, `initiatorGroup`, `steps` (liste ordonnée de `group` + `quorum`), `senderGroup` |
| `maxIntentLifetime` | Durée de vie maximale d'une intention, en secondes |

Le workflow de démonstration du plan, « A×1 → B×1 → C×2 », s'écrit : groupe initiateur A ; étapes B (quorum 1) puis C (quorum 2) ; groupe d'envoi.

```json
{"id":"wf-main","name":"Transfert standard","account":"acc-main","intentKind":"eth.transfer",
 "initiatorGroup":"grp-a","steps":[{"group":"grp-b","quorum":1},{"group":"grp-c","quorum":2}],
 "senderGroup":"grp-send"}
```

### 6.2 Approbation — `custody.config-approval`

```json
{"typ":"custody.config-approval","v":1,"id":"dZCpfZY60tcJhDgt-aoMag","signer":"albert","iat":1795000700,
 "config":"a778177dc660c235290c94c2bec0c1191333a26af04b0fdc7fd421a14ffc1138","seq":1}
```

`config` est l'empreinte de la version approuvée, `seq` son numéro d'ordre.

### 6.3 Enrôlement — `custody.enrolment`

```json
{"typ":"custody.enrolment","v":1,"id":"FbypRci91NFXMqpEQO3Eow","signer":"bruno","iat":1795000100,
 "invitation":"INVITATION-DEMO-0001","keys":[{"alg":"ES256","pub":"BBcnUaRtR3EKw9XK…"}]}
```

L'objet est signé par les clés qu'il présente : il prouve qu'elles sont détenues. Il **n'inscrit rien** : une clé n'est inscrite que par une version de configuration approuvée. Le déroulé de l'enrôlement (invitation, contrôle de l'empreinte de la clé par l'administrateur) sera précisé au lot 4 ; ce format est provisoire jusque-là.

### 6.4 Connexion — `custody.login`

```json
{"typ":"custody.login","v":1,"id":"ESdbXAn3fAYaXVgrqPLBMA","signer":"bruno","iat":1795001000,
 "aud":"http://localhost:8081","challenge":"LdAL134CIs7YgmZUganB2fkHMJ0W4F7QB6HqY5KEd6k","exp":1795001060}
```

`aud` est l'adresse du serveur de workflows, `challenge` le défi qu'il vient de rendre. Un type distinct empêche qu'une réponse de connexion serve de validation, et inversement.

### 6.5 Intention — `custody.intent`

```json
{"typ":"custody.intent","v":1,"id":"MlFCvp7uATsLVdqSzLxIow","signer":"bruno","iat":1795002000,
 "config":"a778177dc660c235290c94c2bec0c1191333a26af04b0fdc7fd421a14ffc1138",
 "account":"acc-main","kind":"eth.transfer",
 "params":{"network":"local","to":"0x70997970c51812dc3a010c7d01b50e0d17dc79c8","amountWei":"250000000000000000"},
 "exp":1795005600}
```

| Champ | Contenu |
|---|---|
| `config` | Empreinte de la version de configuration selon laquelle l'intention est jugée |
| `account` | Compte émetteur |
| `kind` | Type d'intention ; aujourd'hui `eth.transfer`. Extensible : un nouveau type apporte son propre `params` |
| `params.network` | Réseau ; doit être celui du compte |
| `params.to` | Destinataire |
| `params.amountWei` | Montant en wei, strictement positif |
| `exp` | Expiration ; au plus `iat + maxIntentLifetime` |

La passerelle construit la transaction Ethereum à partir de cet objet et de lui seul ; nonce et frais sont fixés par elle au moment de l'envoi, sous les plafonds de la configuration.

### 6.6 Validation ou rejet — `custody.validation`

```json
{"typ":"custody.validation","v":1,"id":"5Epm74nE9M8NXzjuOofSYw","signer":"david","iat":1795002200,
 "intent":"30f145afab8a15b5a1d2715711bdbe61f705f977c19dade1fffab14dfbeb506f","step":2,"decision":"approve",
 "prev":["2705f329e2dec2c900a9b04ebe66e8d6527889b2d961d9a5752273894bc0b5fb"]}
```

| Champ | Contenu |
|---|---|
| `intent` | Empreinte de l'intention |
| `step` | Numéro de l'étape, à partir de 1 |
| `decision` | `approve` ou `reject` |
| `prev` | Empreintes, triées par ordre croissant, des validations retenues à l'étape précédente ; liste vide à l'étape 1 |
| `comment` | Facultatif, 500 caractères au plus |

### 6.7 Ordre d'envoi — `custody.send-order`

```json
{"typ":"custody.send-order","v":1,"id":"x4AXgi-DLgJINIk2PIfl9w","signer":"fanny","iat":1795002300,
 "intent":"30f145afab8a15b5a1d2715711bdbe61f705f977c19dade1fffab14dfbeb506f",
 "validations":["b8c49f310344d3899de04dfe465afee1a3f6ad15895fce3b91abddf1fc1096f0",
                "e0ff5049f03e0c3ddd8237fc8016a639d796998357b5b50dc67d92349437ea02"],
 "exp":1795002900}
```

`validations` : empreintes, triées, des validations de la dernière étape. `exp` est choisi par l'expéditeur ; l'expiration de l'intention borne de toute façon l'ensemble.

### 6.8 Annulation — `custody.cancellation`

```json
{"typ":"custody.cancellation","v":1,"id":"…","signer":"bruno","iat":1795002050,
 "intent":"30f145afab8a15b5a1d2715711bdbe61f705f977c19dade1fffab14dfbeb506f","comment":"Erreur de bénéficiaire"}
```

Signée par le créateur de l'intention, et par lui seul. `comment` est facultatif (500 caractères au plus). Comme le rejet, l'annulation est appliquée par le serveur de workflows : la passerelle ne la voit pas (voir `SECURITY.md`, limite 4).

## 7. Règles

Les règles sont codées dans `backend/custody-rules`. Elles sont pures : ni base, ni réseau, ni horloge (l'instant courant est un paramètre). Chaque règle a son code de refus et au moins un vecteur de test. Dans chaque liste ci-dessous, les contrôles se font **dans l'ordre** et le premier qui échoue donne son code.

Lire un objet signé, dans toutes ces règles, veut dire : lire l'enveloppe (5.3, lecture), contrôler le type attendu, contrôler la forme (section 6), trouver le signataire dans la configuration, puis vérifier ses signatures (5.3, vérification). Les codes `ENV_*` et `OBJ_*` peuvent donc sortir de chacune de ces règles.

### 7.1 Chaîne de configuration

```mermaid
flowchart LR
    A["Ancre : empreinte de la version 0,<br/>inscrite à la main dans la passerelle"] --> V0
    V0["Version 0<br/>administrateurs, quorum<br/>ni compte ni workflow"] -->|"prev"| V1["Version 1"]
    V1 -->|"prev"| V2["Version 2"]
    AP1["Approbations signées<br/>par le quorum des administrateurs<br/>de la version 0"] -.->|"config"| V1
    AP2["Approbations signées<br/>par le quorum des administrateurs<br/>de la version 1"] -.->|"config"| V2
```

Une chaîne ne contient que des versions qui ont passé toutes les règles. La **version courante** est la dernière.

**Version initiale** :

| # | Règle | Code de refus |
|---|---|---|
| 1 | Son empreinte est l'ancre inscrite chez celui qui vérifie | `CFG_ANCHOR_MISMATCH` |
| 2 | `seq` vaut 0 et `prev` est nul | `CFG_INITIAL_FORM` |
| 3 | Elle est signée par l'un des administrateurs qu'elle déclare | `CFG_AUTHOR_NOT_ADMIN` |
| 4 | Elle respecte les règles de publication (7.2) | `CFG_*` |
| 5 | Elle ne contient ni compte ni workflow | `CFG_INITIAL_NOT_EMPTY` |

**Version N+1**, présentée avec ses approbations :

| # | Règle | Code de refus |
|---|---|---|
| 1 | `seq` = numéro de la version courante + 1 | `CFG_SEQ` |
| 2 | `prev` = empreinte de la version courante | `CFG_PREV_MISMATCH` |
| 3 | L'auteur est un administrateur **de la version N** ; ses clés sont celles de la version N | `CFG_AUTHOR_NOT_ADMIN` |
| 4 | Elle respecte les règles de publication (7.2) | `CFG_*` |
| 5 | Chaque approbation cite l'empreinte de la version… | `CFG_APPROVAL_WRONG_CONFIG` |
| 6 | … et son numéro d'ordre | `CFG_APPROVAL_WRONG_SEQ` |
| 7 | Chaque approbation est signée par un administrateur de la version N | `CFG_APPROVAL_NOT_ADMIN` |
| 8 | Un administrateur n'approuve qu'une fois | `CFG_APPROVAL_DUPLICATE` |
| 9 | Il y a au moins `adminQuorum` (de la version N) approbations | `CFG_QUORUM_NOT_MET` |

- Une seule approbation non valable fait refuser la publication, même si le quorum est atteint par les autres.
- L'auteur n'est compté dans le quorum que s'il signe lui aussi une approbation.
- Il peut y avoir plus d'approbations que le quorum.
- Deux versions ne peuvent pas citer la même version précédente : la chaîne n'a pas de branche.

### 7.2 Règles de publication

Ce qu'une version doit respecter par elle-même :

| # | Règle | Code de refus |
|---|---|---|
| 1 | Pas deux personnes du même identifiant, administrateurs et utilisateurs confondus ; pas deux groupes, réseaux, comptes ou workflows du même identifiant | `CFG_DUPLICATE_ID` |
| 2 | Chaque clé inscrite est un point de la courbe | `CFG_KEY_INVALID` |
| 3 | Une personne n'a pas deux fois la même clé | `CFG_KEY_REPEATED` |
| 4 | Une clé ne sert pas à deux personnes | `CFG_KEY_SHARED` |
| 5 | `adminQuorum` ne dépasse pas le nombre d'administrateurs | `CFG_ADMIN_QUORUM` |
| 6 | Aucun administrateur ne figure dans un groupe | `CFG_ADMIN_IN_GROUP` |
| 7 | Tout membre d'un groupe est un utilisateur | `CFG_UNKNOWN_REFERENCE` |
| 8 | Pour chaque réseau, le plafond du pourboire ne dépasse pas celui du prix du gaz | `CFG_FEE_CAPS` |
| 9 | Le réseau de chaque compte existe | `CFG_UNKNOWN_REFERENCE` |
| 10 | Pas deux comptes de même adresse sur un même réseau, ni de même `keyRef` | `CFG_ACCOUNT_DUPLICATE` |
| 11 | Le compte et les groupes de chaque workflow existent | `CFG_UNKNOWN_REFERENCE` |
| 12 | Un seul workflow par compte et par type d'intention | `CFG_WORKFLOW_DUPLICATE` |
| 13 | Chaque workflow peut être déroulé par des personnes toutes distinctes | `CFG_WORKFLOW_UNSATISFIABLE` |

Règle 13 : il faut pouvoir choisir un créateur dans le groupe initiateur, autant de valideurs que le quorum dans le groupe de chaque étape et un expéditeur dans le groupe d'envoi, **tous différents**. Compter les membres de chaque groupe ne suffit pas quand les groupes se recouvrent : c'est un problème d'affectation, résolu comme tel (couplage dans un graphe biparti).

Un administrateur n'est jamais un utilisateur (règles 1 et 6) : celui qui approuve les règles n'est pas celui qui les applique.

### 7.3 Transaction : le dossier complet

```mermaid
flowchart LR
    C["Version de configuration"]
    I["Intention<br/>signée par le créateur"] -->|"config"| C
    V1["Validations de l'étape 1<br/>prev = []"] -->|"intent"| I
    V2["Validations de l'étape 2<br/>prev = validations de l'étape 1"] -->|"intent"| I
    V2 -->|"prev"| V1
    S["Ordre d'envoi<br/>signé par l'expéditeur"] -->|"intent"| I
    S -->|"validations"| V2
```

C'est ce que la passerelle vérifie d'un bloc avant de faire signer (contrôles 2 à 8 du plan). Une transaction est jugée selon la version que cite son intention : c'est dans cette version que l'on cherche le compte, le workflow, les groupes et les clés.

**Intention** :

| # | Règle | Code de refus |
|---|---|---|
| 1 | La version citée est dans la chaîne | `TX_CONFIG_UNKNOWN` |
| 2 | Le signataire est un utilisateur de cette version (un administrateur ne l'est pas) | `TX_SIGNER_UNKNOWN` |
| 3 | Le compte existe | `TX_ACCOUNT_UNKNOWN` |
| 4 | Un workflow existe pour ce compte et ce type d'intention | `TX_NO_WORKFLOW` |
| 5 | `params.network` est le réseau du compte | `TX_NETWORK_MISMATCH` |
| 6 | Le créateur est membre du groupe initiateur | `TX_CREATOR_NOT_INITIATOR` |
| 7 | Le compte est actif | `TX_ACCOUNT_INACTIVE` |
| 8 | `iat` ne dépasse pas l'instant courant de plus de 300 secondes | `TX_INTENT_NOT_YET_VALID` |
| 9 | 0 < `exp` − `iat` ≤ `maxIntentLifetime` | `TX_INTENT_LIFETIME` |
| 10 | L'instant courant est avant `exp` | `TX_INTENT_EXPIRED` |

Règle 8 : sans elle, une intention datée d'un an dans le futur vivrait un an de plus que la durée maximale. Les 300 secondes tolèrent l'avance de l'horloge d'un navigateur.

**Validations**, chacune dans l'ordre où le dossier les donne :

| # | Règle | Code de refus |
|---|---|---|
| 11 | Elle cite l'empreinte de l'intention | `TX_VALIDATION_WRONG_INTENT` |
| 12 | Son étape existe dans le workflow | `TX_STEP_UNKNOWN` |
| 13 | Son signataire est un utilisateur de la version citée | `TX_SIGNER_UNKNOWN` |
| 14 | Il est membre du groupe de l'étape | `TX_VALIDATOR_NOT_IN_GROUP` |
| 15 | Elle ne figure qu'une fois | `TX_VALIDATION_DUPLICATE` |
| 16 | Ce n'est pas un rejet | `TX_REJECTED` |

Puis, étape par étape :

| # | Règle | Code de refus |
|---|---|---|
| 17 | L'étape a au moins son quorum… | `TX_QUORUM_NOT_MET` |
| 18 | … et pas davantage : **exactement** le quorum | `TX_QUORUM_EXCEEDED` |
| 19 | Chaque validation cite dans `prev` exactement les validations de l'étape précédente (aucune à l'étape 1) | `TX_STEP_ORDER` |

**Ordre d'envoi** :

| # | Règle | Code de refus |
|---|---|---|
| 20 | Il cite l'empreinte de l'intention | `TX_SEND_ORDER_WRONG_INTENT` |
| 21 | Il cite exactement les validations de la dernière étape | `TX_SEND_ORDER_WRONG_VALIDATIONS` |
| 22 | Son signataire est un utilisateur de la version citée | `TX_SIGNER_UNKNOWN` |
| 23 | Il est membre du groupe d'envoi | `TX_SENDER_NOT_IN_GROUP` |
| 24 | L'instant courant est avant son `exp` | `TX_SEND_ORDER_EXPIRED` |

**Personnes distinctes** :

| # | Règle | Code de refus |
|---|---|---|
| 25 | Le créateur ne valide pas | `TX_CREATOR_VALIDATES` |
| 26 | Le créateur n'envoie pas | `TX_CREATOR_SENDS` |
| 27 | Personne d'autre n'agit deux fois (deux étapes, deux validations d'une étape, validation puis envoi) | `TX_PERSON_REPEATED` |
| 28 | Aucune clé ne sert à deux signataires | `TX_KEY_REPEATED` |

Les règles 25 à 27 se contrôlent acteur par acteur, dans l'ordre : créateur, valideurs étape par étape, expéditeur. La règle 28 double la règle de publication 4, à laquelle on ne se fie pas.

**Configuration inchangée** — si la version citée n'est pas la version courante, ce qui concerne la transaction doit être identique dans les deux :

| # | Règle | Code de refus |
|---|---|---|
| 29 | Le compte : réseau, adresse, clé du HSM, activité | `TX_CONFIG_CHANGED_ACCOUNT` |
| 30 | Le réseau du compte : identifiant de chaîne | `TX_CONFIG_CHANGED_NETWORK` |
| 31 | Le workflow : groupe initiateur, étapes, groupe d'envoi | `TX_CONFIG_CHANGED_WORKFLOW` |
| 32 | Chaque signataire est toujours un utilisateur… | `TX_CONFIG_CHANGED_USER` |
| 33 | … avec les mêmes clés | `TX_CONFIG_CHANGED_KEY` |
| 34 | Chaque groupe du workflow a les mêmes membres | `TX_CONFIG_CHANGED_GROUP` |

- Les libellés (`name`) ne comptent pas : renommer un groupe ne fait pas tomber les transactions en cours.
- Les plafonds de frais peuvent changer : ce sont ceux de la **version courante** qui s'appliquent à l'envoi.
- Une transaction refusée pour l'une de ces raisons doit être recréée selon la version courante.

L'ordre des étapes est ainsi vérifiable sans faire confiance au serveur de workflows : une validation de l'étape 2 ne peut pas avoir été signée avant que celles de l'étape 1 existent, puisqu'elle en porte les empreintes.

Le dossier vérifié rend à la passerelle ce qu'il lui faut pour construire la transaction : le destinataire et le montant de l'intention, et, pris dans la version courante, l'adresse et la clé du compte, l'identifiant de chaîne et les plafonds de frais.

### 7.4 Transaction : objet par objet

Le serveur de workflows applique les mêmes règles au fil de l'eau, avec le même code.

**À la création** : règles 1 à 10 sur l'intention, puis 29 à 34 pour le créateur.

**À chaque validation ou rejet**, connaissant les validations déjà admises :

| # | Règle | Code de refus |
|---|---|---|
| a | L'intention n'est pas expirée | `TX_INTENT_EXPIRED` |
| b | La transaction ne porte pas déjà un rejet | `TX_REJECTED` |
| c | Il reste une étape à valider | `TX_ALREADY_VALIDATED` |
| d | Règles 11 à 14 | |
| e | La validation porte sur l'étape en cours | `TX_STEP_NOT_CURRENT` |
| f | Elle n'a pas déjà été admise | `TX_VALIDATION_DUPLICATE` |
| g | Règles 25, 27 et 28 : ni le créateur, ni quelqu'un qui a déjà agi | |
| h | `prev` cite exactement les validations admises de l'étape précédente | `TX_STEP_ORDER` |
| i | Règles 29 à 34 pour ce valideur | |

L'étape en cours est la première qui n'a pas son quorum. Un rejet (`decision` = `reject`) obéit aux mêmes règles qu'une validation ; une fois admis, il arrête la transaction.

**À l'annulation** :

| # | Règle | Code de refus |
|---|---|---|
| j | Elle cite l'empreinte de l'intention | `TX_CANCEL_WRONG_INTENT` |
| k | Son signataire est le créateur | `TX_CANCEL_NOT_CREATOR` |

Les règles ne disent pas si l'annulation arrive à temps : seul le serveur de workflows sait si l'envoi a commencé.

**À l'ordre d'envoi** : le dossier complet, section 7.3.

**Avancement** — ce que les règles déduisent des validations admises :

| État | Condition |
|---|---|
| Rejetée | Un rejet a été admis |
| Expirée | L'instant courant a atteint `exp` |
| En attente de validation, étape *i* | *i* est la première étape sans quorum |
| Validée, prête à envoyer | Toutes les étapes ont leur quorum |

Un rejet l'emporte sur l'expiration. Les autres états du plan (« Envoi en cours », « Envoyée », « Confirmée », « Échec », « Annulée ») dépendent de faits que seuls les serveurs connaissent.

## 8. Fichier de clé

La clé privée d'une personne ne quitte le navigateur que dans ce fichier, remis à l'utilisateur à l'enrôlement (export obligatoire). La même forme sert au rangement de la clé dans le navigateur : la clé en clair n'existe que le temps d'une signature, et le mot de passe est redemandé à chaque fois.

```json
{
  "typ": "custody.keyfile",
  "v": 1,
  "alg": "ES256",
  "pub": "BBcnUaRtR3EKw9XK6fYpnoKbQb8fqZxgX1GM-tXPT0jznwvea3gVKre_BQAgkqhNWpD0Q-AJDWKw2Z3TSYpSDSs",
  "kdf": { "name": "PBKDF2-HMAC-SHA256", "iterations": 600000, "salt": "8447BsB5U0HgNCJ_otX1NA" },
  "cipher": { "name": "AES-256-GCM", "iv": "5oPWg3MbNH6dWdsu" },
  "ciphertext": "xOKmULJ-zTXpg4-_vcltJU9WcU_JIvhBZ1WpFtfpwSOG5ekZ…"
}
```

| Élément | Règle |
|---|---|
| Mot de passe | Normalisé en NFC, puis encodé en UTF-8 |
| Clé de chiffrement | PBKDF2-HMAC-SHA256, sel de 16 octets, `iterations` entre 600 000 et 10 000 000, 32 octets de sortie |
| Chiffrement | AES-256-GCM, vecteur d'initialisation de 12 octets, étiquette de 16 octets ajoutée à la fin du chiffré |
| Texte chiffré | La clé privée au format PKCS#8 (DER) |
| Données liées (AAD) | Octets UTF-8 de `custody.keyfile:1:<alg>:<pub>` : les champs en clair ne peuvent pas être échangés entre deux fichiers |

Lecture, dans l'ordre :

| # | Contrôle | Code de refus |
|---|---|---|
| 1 | Taille ≤ 8 192 octets ; JSON strict ; exactement les membres ci-dessus, du bon type | `KEYFILE_MALFORMED` |
| 2 | `v`, `alg`, `kdf.name`, `cipher.name` connus | `KEYFILE_UNSUPPORTED` |
| 3 | Base64url strict ; clé publique de 65 octets, sel de 16, vecteur de 12, chiffré d'au moins 16 | `KEYFILE_MALFORMED` |
| 4 | Nombre d'itérations dans l'intervalle admis (contrôlé avant tout calcul) | `KEYFILE_WEAK_KDF` |
| 5 | Déchiffrement authentifié | `KEYFILE_DECRYPT` |
| 6 | La clé déchiffrée est bien celle de `pub` | `KEYFILE_KEY_MISMATCH` |

Un mauvais mot de passe et un fichier altéré donnent le même refus (`KEYFILE_DECRYPT`). Dans le navigateur, la clé relue est importée **non extractible**.

## 9. Codes de refus

| Code | Cause |
|---|---|
| `ENV_TOO_LARGE` | Enveloppe trop grande |
| `ENV_MALFORMED` | Enveloppe qui n'est pas du JSON strict, ou membres inattendus |
| `ENV_BASE64` | Valeur base64url mal formée ou non canonique |
| `ENV_PAYLOAD_JSON` | Contenu qui n'est pas un objet JSON strict |
| `ENV_PAYLOAD_FIELDS` | Champ commun manquant ou mal formé |
| `ENV_HEADER` | En-tête protégé mal formé |
| `ENV_ALG` | Algorithme inconnu |
| `ENV_TYPE_MISMATCH` | Type de l'en-tête différent du type du contenu |
| `ENV_SIG_DUPLICATE` | Deux signatures de la même clé |
| `ENV_TYPE_UNEXPECTED` | Objet d'un type présenté pour un autre |
| `ENV_KEY_INVALID` | Clé publique fournie mal formée |
| `ENV_KEY_UNKNOWN` | Signature d'une clé non inscrite pour le signataire |
| `ENV_ALG_MISMATCH` | Algorithme différent de celui de la clé inscrite |
| `ENV_KEY_MISSING` | Une clé inscrite n'a pas signé |
| `ENV_SIG_INVALID` | Signature fausse |
| `KEYFILE_MALFORMED` | Fichier de clé mal formé |
| `KEYFILE_UNSUPPORTED` | Version ou algorithme inconnu |
| `KEYFILE_WEAK_KDF` | Nombre d'itérations hors de l'intervalle admis |
| `KEYFILE_DECRYPT` | Mauvais mot de passe ou fichier altéré |
| `KEYFILE_KEY_MISMATCH` | La clé chiffrée n'est pas celle annoncée |

Les codes de la forme des objets (`OBJ_*`) sont en tête de la section 6 ; ceux de la chaîne de configuration et des règles de publication (`CFG_*`) dans les sections 7.1 et 7.2 ; ceux d'une transaction (`TX_*`) dans les sections 7.3 et 7.4. La liste de référence est l'énumération `ErrorCode` de `backend/custody-protocol`.

## 10. Vecteurs de test

| Fichier | Contenu |
|---|---|
| `protocol/vectors/keys.json` | Clés de test des personnages du scénario. Publiques : elles ne protègent rien |
| `protocol/vectors/strict-json.json` | 76 textes à accepter ou à refuser |
| `protocol/vectors/envelopes.json` | 73 enveloppes : le scénario de démonstration complet, une enveloppe signée par chacun des trois langages, et un cas par cause de refus |
| `protocol/vectors/keyfiles.json` | 21 fichiers de clé : un par producteur (Python, Chromium) et un cas par cause de refus |
| `protocol/vectors/eip1559.json` | 7 transferts EIP-1559 signés par eth-account, référence de la couche Ethereum |
| `protocol/vectors/objects.json` | 86 objets correctement signés, de forme conforme ou non ; chaque cas dit aussi ce que le schéma JSON doit en penser |
| `protocol/vectors/config-chains.json` | 62 chaînes de configuration : suites de versions et d'approbations, acceptées ou refusées |
| `protocol/vectors/transactions.json` | 124 cas : dossiers complets, intentions, validations candidates, annulations, avancement |

Dans ces fichiers, les textes (enveloppe, fichier de clé, entrée JSON) sont donnés en base64url, parce que leurs octets exacts comptent. Chaque cas porte son nom, sa description, ce qu'il faut fournir au vérificateur et le résultat attendu : `OK` ou un code de refus.

Les vecteurs sont produits par `tools/gen_vectors.py` (voir `docs/EXPLOITATION.md`). Une implémentation est conforme si elle rend, pour chaque cas, exactement le résultat attendu.

Les quatre premiers fichiers de vecteurs sont rejoués par les trois langages. Les trois derniers éprouvent les règles, codées en Java seulement ; ils sont construits par l'outillage Python, qui ne partage aucun code avec ce qu'il éprouve. Le résultat attendu de chaque cas vient de ce texte, pas d'une implémentation.

Les producteurs Python sont déterministes (signatures RFC 6979, identifiants et dates fixes) : régénérer redonne les mêmes fichiers, à l'octet près, et un test vérifie que les fichiers du dépôt sont bien ceux que les producteurs écrivent.

## 11. Évolutions prévues

| Évolution | Place déjà faite dans le format |
|---|---|
| Seconde signature post-quantique (ML-DSA-65) | Liste `keys` par personne, liste `signatures` par enveloppe, `alg` par signature ; règle « toutes les clés inscrites signent » |
| YubiKey (WebAuthn) | Interface `Signer` qui rend une entrée de signature complète ; membre `header` réservé |
| Autres types d'intention (jeton, émission) | `kind` + `params` propres à chaque type ; `intentKind` par workflow |
| Autres réseaux | Liste `networks`, `params.network` dans l'intention |

## 12. Points ouverts

- **Enrôlement** : format provisoire (6.3), à préciser au lot 4. Aucune règle ne s'y applique encore au-delà de la forme.
- **Connexion** : le contrôle du défi, du destinataire et de l'expiration d'une réponse de connexion appartient au serveur de workflows (lot 4).
- **Durée de vie de l'ordre d'envoi** : libre aujourd'hui (l'expiration de l'intention la borne). À resserrer si l'usage le demande.
