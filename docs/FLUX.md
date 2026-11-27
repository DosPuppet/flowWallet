# Workflows, flux et échanges

État au lot 7 (26/11/2026). Ce document décrit qui parle à qui, dans quel ordre et avec quels objets. Le format de ces objets est dans `PROTOCOL.md` ; les composants sont décrits dans `ARCHITECTURE.md`.

Chaque flux porte son état :

- **Prouvé au lot N** : le flux existe dans le code et un test automatique le joue.
- **Règles codées au lot 1** : les règles que le flux applique sont codées et éprouvées (`custody-rules`) ; les échanges entre composants restent à coder.
- **Prévu (lot N)** : le flux est spécifié ici d'après le plan ; il sera codé au lot indiqué, et ce document sera mis à jour avec les adresses exactes de l'API.

| Flux | État |
|---|---|
| 1. Signer un objet dans le navigateur | Prouvé au lot 0 (bibliothèque partagée) et au lot 5 (à l'écran, `SignPanel`) |
| 2. Vérifier un objet signé | Prouvé au lot 0 dans les trois langages |
| 3. Signer et diffuser une transaction Ethereum | Prouvé aux lots 0, 2 et 3 : nœud, HSM simulé et passerelle réels |
| 4. Publier une version de configuration | Prouvé au lot 4 par l'API, au lot 6 à l'écran |
| 5. Initialiser, enrôler une personne, se connecter | Prouvé au lot 4 par l'API, aux lots 5 et 6 à l'écran |
| 6. Transaction de bout en bout | Prouvé au lot 4 par l'API, au lot 5 à l'écran, sur les quatre services réels |
| 7. Contrôles de la passerelle | Prouvé au lot 3 |
| 8. Preuves croisées du lot 0 | Prouvé au lot 0 |
| 9. Les règles, événement par événement | Prouvé au lot 1 |
| 10. Du côté des écrans | Prouvé aux lots 5 et 6, dans Chromium |

## 1. Signer un objet dans le navigateur

Ce flux est le même pour tous les objets : intention, validation, rejet, ordre d'envoi, version de configuration, approbation, connexion.

```mermaid
sequenceDiagram
    actor P as Personne
    participant App as Application (wallet ou concepteur)
    participant Lib as Bibliothèque partagée
    participant WC as WebCrypto

    App->>Lib: contenu à signer (objet)
    Lib-->>App: octets exacts du contenu
    App->>P: affiche ce qui va être signé
    P->>App: mot de passe
    App->>Lib: ouvrir la clé (fichier de clé chiffré, mot de passe)
    Lib->>WC: dériver la clé de chiffrement (PBKDF2)
    Lib->>WC: déchiffrer (AES-256-GCM)
    Lib->>WC: importer la clé privée, non extractible
    Lib-->>App: Signer
    App->>Lib: signer les octets du contenu
    Lib->>WC: signature ES256 de « en-tête protégé . contenu »
    Lib-->>App: enveloppe signée
    Note over App,Lib: la clé en clair n'existe que le temps de la signature
```

Trois points à retenir :

- l'écran affiche les octets qui sont signés, pas une reconstruction ;
- le mot de passe est demandé à chaque signature ;
- l'enveloppe produite part telle quelle vers le serveur, qui la stocke telle quelle.

Code : `signEnvelope`, `openKeyFile`, `WebCryptoSigner` dans `frontend/projects/shared/src/lib/crypto` ; à l'écran, `SignPanel` (`ui/sign-panel.ts`) et `IdentityService.sign` (`session/identity.service.ts`). Le fichier de clé chiffré est lu dans IndexedDB à chaque signature ; un mot de passe faux ne signe rien (`KEYFILE_DECRYPT`).

## 2. Vérifier un objet signé

```mermaid
flowchart TB
    E["Enveloppe reçue (octets)"] --> P["Lecture : taille, forme,<br/>base64url, JSON strict,<br/>champs communs, en-têtes"]
    P -->|"refus"| R1["Code ENV_… de la lecture"]
    P --> K["L'appelant cherche dans la configuration<br/>les clés inscrites pour « signer »"]
    K --> V["Vérification : type attendu,<br/>toutes les clés inscrites ont signé,<br/>aucune autre, signatures justes"]
    V -->|"refus"| R2["Code ENV_… de la vérification"]
    V --> O["Objet accepté :<br/>contenu, signataire, empreinte"]
    O --> T["Règles propres au type<br/>(lot 1 : custody-rules)"]
```

La clé de vérification ne vient jamais de l'objet : elle vient de la configuration. Le détail et l'ordre des contrôles sont dans `PROTOCOL.md`, section 5.3.

Le même objet est vérifié à trois endroits, avec trois implémentations qui s'accordent : dans le navigateur avant affichage, par le serveur de workflows à la réception, par la passerelle avant de faire signer.

## 3. Signer et diffuser une transaction Ethereum

C'est la fin du chemin : la passerelle a tout vérifié et passe à l'exécution.

```mermaid
sequenceDiagram
    participant GW as Passerelle (chain-evm)
    participant HSM as HSM
    participant N as Nœud Ethereum

    GW->>N: identifiant du réseau, nonce du compte, frais de base
    N-->>GW: valeurs courantes
    GW->>GW: construit le transfert EIP-1559 à partir de l'intention
    GW->>GW: condensat = Keccak-256(0x02 || rlp(transaction))
    GW->>HSM: signer le condensat avec la clé du compte
    HSM-->>GW: signature brute r || s (64 octets)
    GW->>GW: ramène s à sa forme basse
    GW->>GW: cherche l'indice de récupération (0 ou 1)
    GW->>GW: l'adresse retrouvée doit être celle du compte
    GW->>N: transaction signée (eth_sendRawTransaction)
    N-->>GW: identifiant de la transaction, puis reçu
```

Le HSM ne voit qu'un condensat de 32 octets : il ne sait rien d'Ethereum. C'est donc la passerelle qui calcule ce qu'Ethereum exige en plus d'une signature ECDSA ordinaire :

- **forme basse de `s`** : `(r, s)` et `(r, n − s)` sont deux signatures valides ; Ethereum n'admet que celle dont `s` est dans la moitié basse ;
- **indice de récupération** : il dit laquelle des deux clés publiques possibles a signé ; on le trouve en essayant 0 puis 1 ;
- **contrôle de l'adresse** : si aucune des deux ne redonne l'adresse du compte, la signature n'est pas celle de ce compte et rien n'est diffusé.

Prouvé au lot 0 :

- `Eip1559VectorsTest` : la transaction assemblée est identique, à l'octet près, à celle que produit eth-account (Python) pour la même clé, que le HSM rende `s` en forme basse ou haute ;
- `LocalNodeTransferIT` : un nœud local (anvil) accepte un transfert de 0,25 ETH signé par un HSM de test qui ne voit que le condensat ; les soldes et le nonce changent comme attendu ; une signature faite par une autre clé n'atteint jamais le nœud.

Prouvé au lot 2, côté HSM :

- `HsmApiTest` : les trois opérations à travers HTTP, le refus de tout appel sans jeton, l'absence de toute autre opération ;
- `Secp256k1Test` : pour la même clé et le même condensat, le HSM simulé rend la signature d'eth-account, à la forme de `s` près ;
- `tools/tests/test_hsm_simulator.py` : le service lancé comme un vrai processus signe le condensat d'une transaction, et eth-account retrouve dans la transaction assemblée l'adresse de la clé.

Au lot 3, la passerelle ajoutera ce qui entoure ce noyau : verrou du compte, réservation du nonce, enregistrement de la transaction non signée puis signée avant diffusion, reprise après un arrêt brutal.

### L'échange avec le HSM

```mermaid
sequenceDiagram
    participant GW as Passerelle
    participant F as HSM : filtre d'accès
    participant V as HSM : coffre
    participant J as Journal
    participant S as Magasin chiffré

    GW->>F: POST /hsm/v1/keys/{ref}/sign, jeton, condensat
    alt jeton absent ou faux
        F->>J: REFUSED_UNAUTHORIZED
        F-->>GW: 401 HSM_UNAUTHORIZED
    else jeton juste
        F->>V: signer(ref, condensat)
        V->>S: la référence existe ?
        alt référence inconnue ou condensat mal formé
            V->>J: REFUSED_KEY_UNKNOWN ou REFUSED_DIGEST_INVALID
            V-->>GW: 404 ou 400
        else
            V->>J: DIGEST_SIGNED (référence, condensat)
            Note over V,J: la ligne est sur le disque avant toute signature
            V->>S: déchiffrer la clé privée
            V->>V: signer, puis effacer la clé de la mémoire
            V-->>GW: 200 signature r || s
        end
    end
```

Le HSM ne sait rien de la transaction : il reçoit 32 octets et en rend 64. Le journal garde quelle clé a signé quel condensat, et à quel instant ; c'est la passerelle (lot 3) qui gardera le lien entre ce condensat et la transaction.

Création d'une clé : le coffre tire la clé, l'écrit chiffrée dans le magasin (fichier réécrit d'un coup), consigne `KEY_CREATED` avec la clé publique, puis rend la référence. La passerelle lit ensuite la clé publique, en déduit l'adresse du compte, et les administrateurs inscrivent référence et adresse dans une version de configuration (flux 4).

## 4. Publier une version de configuration

*Prouvé au lot 4 par l'API (`Drafts`, `ConfigStore` ; `tools/tests/test_workflow_server.py`) et au lot 6 à l'écran (`tools/tests/test_designer.py`). Ce que le concepteur contrôle lui-même avant de faire signer est en section 10.*

```mermaid
sequenceDiagram
    actor A1 as Administrateur (auteur)
    actor A2 as Autre administrateur
    participant D as Concepteur
    participant WS as Serveur de workflows
    participant GW as Passerelle

    A1->>D: modifie utilisateurs, groupes, comptes, workflows
    D->>WS: brouillon (non signé, modifiable)
    A1->>D: fige le brouillon
    D->>D: version N+1 complète, signée par l'auteur (custody.config)
    D->>WS: version signée
    A1->>D: approuve
    D->>WS: approbation signée (custody.config-approval)
    A2->>D: relit ce qui est signé, approuve
    D->>WS: approbation signée
    WS->>GW: version N+1 et approbations
    GW->>GW: rejoue toutes les règles de publication
    GW-->>WS: acceptée : N+1 devient la version courante
    D->>GW: lit la version courante (lecture seule)
    GW-->>D: version N+1
```

- La version initiale (numéro 0) ne suit pas ce flux : son empreinte est inscrite à la main dans la configuration de la passerelle. C'est l'ancre de confiance.
- Le quorum compté est celui des administrateurs **de la version N**, pas de la version qu'on publie.
- La passerelle ne croit pas le serveur : elle revérifie tout (`PROTOCOL.md`, sections 7.1 et 7.2).
- Une seule approbation non valable fait refuser la publication ; l'auteur ne compte dans le quorum que s'il approuve lui aussi.
- Le wallet et le concepteur lisent la version courante auprès de la passerelle : le serveur de workflows ne peut pas les figer sur une ancienne version.

## 5. Initialiser, enrôler une personne, se connecter

*Prouvé au lot 4 par l'API (`Onboarding`, `Sessions`), et à l'écran aux lots 5 (première connexion, connexion) et 6 (initialisation, invitations).*

### Initialisation

Au départ il n'y a rien : ni configuration, ni personne qui puisse se connecter. Deux secrets d'exploitation amorcent le système, et ne servent plus ensuite : le **code d'initialisation** du serveur de workflows, et l'**ancre** de la passerelle.

```mermaid
sequenceDiagram
    actor A as Premier administrateur
    actor B as Autres administrateurs
    actor O as Exploitant
    participant D as Concepteur
    participant WS as Serveur de workflows
    participant GW as Passerelle

    B->>WS: demande d'enrôlement (clé publique, code d'initialisation)
    A->>D: code d'initialisation
    D->>WS: lit les demandes d'enrôlement
    A->>D: compose la version initiale (administrateurs, quorum)
    D->>D: version 0 signée par A
    D->>WS: proposition de la version initiale
    WS->>GW: version 0
    GW-->>WS: refus : ce n'est pas l'ancre (aucune ancre, ou une autre)
    WS-->>D: état « proposée », empreinte à inscrire
    A->>O: empreinte de la version 0, par un autre canal
    O->>GW: inscrit l'ancre dans les réglages, redémarre
    D->>WS: même proposition
    WS->>GW: version 0
    GW-->>WS: acceptée
    WS-->>D: état « initialisé »
```

- L'empreinte de la version initiale passe de l'administrateur à l'exploitant par un canal que le serveur de workflows ne contrôle pas : c'est ce qui fait de l'ancre une ancre.
- Le serveur n'est initialisé que lorsque la passerelle a accepté la version : tant que ce n'est pas le cas, personne ne peut se connecter.
- Le jeu de démonstration (`tools/proof/demo.py`) connaît la version initiale avant de lancer la passerelle : il lui donne l'ancre tout de suite, et la première proposition est acceptée. Le test du concepteur, lui, joue l'ordre réel : la passerelle n'est lancée qu'une fois l'empreinte lue à l'écran. Avec le lancement en une commande, c'est `python tools/run_local.py anchor <empreinte>` qui tient le rôle de l'exploitant (`EXPLOITATION.md`, section 3).
- À l'écran, la version signée et le code d'initialisation sont gardés le temps de l'onglet (`sessionStorage`) pour pouvoir « proposer de nouveau » sans resigner ; ils en sont retirés dès que le système est initialisé.

### Enrôlement

```mermaid
sequenceDiagram
    actor A as Administrateur
    actor U as Personne à enrôler
    participant W as Wallet
    participant WS as Serveur de workflows

    A->>WS: invitation pour « bruno »
    WS-->>A: code d'invitation
    A->>U: code, par un autre canal
    U->>W: choisit un mot de passe
    W->>W: crée la clé, la chiffre, la range dans le navigateur
    W->>U: fichier de clé à conserver (export obligatoire)
    W->>WS: demande d'enrôlement signée par la nouvelle clé, avec le code
    WS->>WS: la clé présentée a bien signé
    WS->>WS: le code est valable, pour cette personne, une seule fois
    A->>WS: lit la demande, vérifie l'identifiant de la clé avec la personne
    A->>WS: inscrit la clé dans une nouvelle version (flux 4)
```

Une demande d'enrôlement n'inscrit rien : seule une version de configuration approuvée inscrit une clé.

L'identifiant de clé que l'administrateur compare avec la personne est calculé par son navigateur, à partir de la demande signée elle-même (section 10).

### Connexion

```mermaid
sequenceDiagram
    actor U as Personne
    participant W as Wallet ou concepteur
    participant WS as Serveur de workflows

    W->>WS: demande un défi
    WS-->>W: défi aléatoire, adresse du serveur (aud), expiration
    U->>W: mot de passe
    W->>W: signe la réponse (custody.login : défi, aud)
    W->>WS: réponse signée
    WS->>WS: signature vérifiée avec les clés de la version courante
    WS->>WS: aud est le sien
    WS->>WS: le défi existe, n'a pas servi, n'est pas expiré
    WS-->>W: jeton de session, rôle
```

Aucun mot de passe ne voyage : il ne sert qu'à déverrouiller la clé, dans le navigateur. La réponse de connexion est un objet d'un type distinct, qui ne peut pas passer pour une validation ; un défi ne sert qu'une fois. La session ne donne aucune autorité : elle dit qui parle, et le serveur exige que chaque objet présenté soit signé par la personne connectée.

## 6. Transaction de bout en bout

*Prouvé au lot 4 par l'API, sur les quatre services réels (`Transactions`, `ExecutionService` ; `tools/tests/test_workflow_server.py`), et au lot 5 à l'écran, depuis cinq navigateurs isolés (`tools/tests/test_wallet.py`).* Exemple avec le workflow de démonstration : bruno crée (groupe A), chloé valide (groupe B, quorum 1), david et emma valident (groupe C, quorum 2), fanny envoie.

```mermaid
sequenceDiagram
    actor B as bruno (créateur)
    actor V as chloé, david, emma (valideurs)
    actor F as fanny (expéditrice)
    participant W as Wallet
    participant WS as Serveur de workflows
    participant GW as Passerelle
    participant HSM as HSM
    participant N as Nœud Ethereum

    B->>W: nouveau transfert
    W->>WS: intention signée
    WS->>WS: transaction « En attente de validation (1/2) »
    V->>W: chloé valide l'étape 1
    W->>WS: validation signée (prev = [])
    V->>W: david puis emma valident l'étape 2
    W->>WS: validations signées (prev = validation de chloé)
    WS->>WS: « Validée, prête à envoyer »
    F->>W: envoie
    W->>WS: ordre d'envoi signé (cite les validations de l'étape 2)
    WS->>GW: dossier d'autorisation
    GW->>GW: contrôles 0 à 10 (flux 7)
    GW->>HSM: condensat à signer
    HSM-->>GW: signature
    GW->>N: transaction signée
    N-->>GW: reçu
    GW-->>WS: « Envoyée », puis « Confirmée »
    WS-->>W: suivi
```

Le **dossier d'autorisation** réunit l'intention, toutes les validations retenues et l'ordre d'envoi, chacun dans son enveloppe signée. Le serveur de workflows le transmet ; il ne peut ni le compléter ni le corriger, puisqu'il n'a aucune clé.

### États d'une transaction

```mermaid
stateDiagram-v2
    state "Créée" as creee
    state "En attente de validation (étape i/n)" as attente
    state "Validée, prête à envoyer" as validee
    state "Envoi en cours" as envoi
    state "Envoyée" as envoyee
    state "Confirmée" as confirmee
    state "Échec" as echec
    state "Rejetée" as rejetee
    state "Annulée" as annulee
    state "Expirée" as expiree

    [*] --> creee
    creee --> attente: intention reçue
    attente --> validee: dernier quorum atteint
    validee --> envoi: ordre d'envoi accepté par la passerelle
    envoi --> envoyee: diffusée
    envoyee --> confirmee: reçu positif
    envoyee --> echec: reçu négatif
    attente --> rejetee: rejet signé à l'étape en cours
    attente --> annulee: annulation signée par le créateur
    validee --> annulee: annulation signée par le créateur
    attente --> expiree: date d'expiration passée
    validee --> expiree: date d'expiration passée
    confirmee --> [*]
    echec --> [*]
    rejetee --> [*]
    annulee --> [*]
    expiree --> [*]
```

Dans l'état « En attente de validation », le numéro d'étape avance chaque fois que le quorum de l'étape en cours est atteint ; la transaction passe à « Validée » quand celui de la dernière étape l'est.

Le créateur annule sa transaction par un objet signé (`custody.cancellation`), tant que l'envoi n'a pas commencé. Rejet et annulation sont appliqués par le serveur de workflows : la passerelle ne les voit pas.

Les quatre premiers états se déduisent des objets signés (`TransactionRules.progress`) ; les autres dépendent de faits que seuls les serveurs connaissent (envoi commencé, reçu du nœud, annulation reçue).

## 7. Contrôles de la passerelle

*Prouvé au lot 3 (`ExecutionService`, `GatewayIT`, `tools/tests/test_gateway.py`).* Repris du plan, dans l'ordre. Chaque refus a son propre code.

| # | Contrôle |
|---|---|
| 0 | Appelant authentifié, tailles bornées, lecture stricte, type de chaque objet |
| 1 | Intention déjà connue : rendre ou reprendre l'exécution enregistrée, sans rien réévaluer |
| 2 | La version citée appartient à la chaîne enregistrée depuis l'ancre |
| 3 | Intention : toutes les clés du signataire ont signé ; il est membre du groupe initiateur du workflow du compte ; expiration et durée de vie maximale respectées |
| 4 | Compte actif, réseau autorisé et conforme à celui du point d'accès, montant positif, destinataire bien formé |
| 5 | Pour chaque étape : exactement le quorum de validations, sur cette intention et cette étape, de membres du bon groupe, citant l'ensemble des validations de l'étape précédente |
| 6 | Ordre d'envoi : cite la dernière étape, signé par un membre du groupe d'envoi, non expiré |
| 7 | Créateur, valideurs et expéditeur tous distincts, par personne et par clé |
| 8 | Compte, workflow, groupes et clés inchangés dans la version courante |
| 9 | Frais et solde sous les plafonds ; au-dessus, refus avant toute réservation et l'ordre d'envoi reste réutilisable |
| 10 | Verrou du compte, refus si une exécution est en attente, réservation du nonce, enregistrement de la transaction non signée |
| 11 | Signature par le HSM ; `s` ramené à sa forme basse ; indice de récupération ; l'adresse retrouvée doit être celle du compte |
| 12 | Enregistrement de la transaction signée, puis diffusion |
| 13 | Journal : un code de refus unique par issue |

Où chaque contrôle est codé, et ce qu'il refuse :

| Contrôles | Code | Refus |
|---|---|---|
| 0 | `AccessFilter`, `StrictBody`, puis la lecture du protocole | `GW_UNAUTHORIZED`, `GW_REQUEST_INVALID`, `GW_REQUEST_TOO_LARGE`, `ENV_*`, `OBJ_*` |
| 1 | `ExecutionService.submit` | Aucun : l'exécution enregistrée est rendue |
| 2 à 8 | `TransactionRules.verifyDossier` | `TX_*` (`PROTOCOL.md`, section 7.3) |
| 4, pour le point d'accès | `ExecutionService.reserve` | `GW_NETWORK_NOT_CONFIGURED`, `GW_CHAIN_MISMATCH` |
| 9 | `ExecutionService.reserve` | `GW_FEE_ABOVE_CAP`, `GW_INSUFFICIENT_BALANCE` |
| 10 | `ExecutionService.reserve`, sous le verrou du compte | `GW_EXECUTION_PENDING` |
| 11 | `ExecutionService.sign`, `SignatureAssembler` | `GW_HSM_UNAVAILABLE` (à réessayer), `GW_HSM_KEY_UNKNOWN`, `GW_SIGNATURE_MISMATCH` |
| 12 | `ExecutionService.sign` (enregistrement), `broadcast` | `GW_NODE_UNAVAILABLE` (à réessayer), `GW_BROADCAST_REFUSED` |
| 13 | `GatewayJournal` | — |

### Vie d'une exécution

```mermaid
stateDiagram-v2
    state "RESERVED : nonce réservé" as reserved
    state "SIGNED : transaction signée enregistrée" as signed
    state "BROADCAST : acceptée par le nœud" as broadcast
    state "CONFIRMED" as confirmed
    state "FAILED" as failed
    state "ABORTED" as aborted

    [*] --> reserved: contrôles 0 à 10 passés
    reserved --> signed: le HSM a signé, l'adresse est la bonne
    reserved --> reserved: HSM injoignable, on réessaiera
    reserved --> aborted: signature d'une autre clé
    signed --> broadcast: le nœud tient la transaction
    signed --> signed: nœud injoignable, on réessaiera
    signed --> aborted: le nœud la refuse
    broadcast --> broadcast: remplacement, mêmes nonce et montant
    broadcast --> confirmed: reçu positif
    broadcast --> failed: reçu négatif
    confirmed --> [*]
    failed --> [*]
    aborted --> [*]
```

Chaque flèche est une écriture en base faite **avant** l'action suivante. Après un arrêt, même brutal, la passerelle relit l'état et repart de là :

| Arrêt survenu… | Au redémarrage |
|---|---|
| avant la réservation | Rien n'est enregistré ; le dossier sera représenté |
| après la réservation, avant la signature | Elle refait signer le même condensat ; le HSM, déterministe, rend la même signature |
| après l'enregistrement de la transaction signée, avant la diffusion | Elle diffuse la transaction enregistrée |
| après la diffusion | Si le nœud connaît déjà la transaction, elle le constate ; puis elle attend le reçu |

Dans tous les cas, un seul nonce, une seule transaction, un seul transfert.

### Deux dossiers en même temps

```mermaid
sequenceDiagram
    participant A as Dossier A
    participant B as Dossier B (même compte)
    participant GW as Passerelle
    participant DB as Base (verrou du compte)

    A->>GW: présentation
    B->>GW: présentation
    GW->>DB: A prend le verrou
    GW->>DB: B attend le verrou
    GW->>DB: A : aucune exécution en cours, nonce réservé, enregistrée
    DB-->>GW: verrou rendu à B
    GW->>DB: B : une exécution est en cours
    GW-->>B: 409 GW_EXECUTION_PENDING, rien d'enregistré
    GW-->>A: 200, exécution en cours
    Note over B,GW: B sera représenté quand A sera minée
```

Le même dossier présenté deux fois en même temps ne donne qu'une exécution : le second appel, une fois le verrou obtenu, trouve celle que le premier vient d'enregistrer.

## 8. Preuves croisées du lot 0

Le lot 0 devait prouver que les trois langages se comprennent avant d'écrire le reste.

```mermaid
flowchart LR
    subgraph signe["Signe"]
        PY1["Python<br/>(cryptography)"]
        JV1["Java<br/>(JDK)"]
        CH1["Chromium<br/>(WebCrypto, clé non extractible)"]
    end
    O(["Même contenu :<br/>l'intention de démonstration"])
    subgraph verifie["Vérifie"]
        PY2["Python"]
        JV2["Java"]
        CH2["Chromium"]
    end
    PY1 --> O
    JV1 --> O
    CH1 --> O
    O --> PY2
    O --> JV2
    O --> CH2
```

| Preuve | Ce qui est joué | Test |
|---|---|---|
| Même objet signé et vérifié dans les trois langages | À chaque lancement, chacun signe le même contenu ; les trois vérifient chaque enveloppe (9 vérifications) et refusent toutes le même contenu modifié | `tools/tests/test_proof_cross.py` |
| Mêmes résultats sur les vecteurs | 72 enveloppes, 76 textes JSON, 21 fichiers de clé : même issue et même code de refus partout | `EnvelopeVectorsTest`, `StrictJsonVectorsTest` (Java) ; `vectors.spec.ts` (TypeScript sous Node) ; `test_vectors_python.py` ; `test_proof_browser.py` (TypeScript dans Chromium) |
| Fichier de clé lu des deux côtés | Écrit par Python, ouvert dans Chromium, et l'inverse ; la clé relue signe un objet que les trois langages vérifient ; un mauvais mot de passe est refusé des deux côtés | `tools/tests/test_proof_cross.py` |
| L'enveloppe est un JWS standard | Une bibliothèque JOSE du commerce (Nimbus) vérifie les enveloppes valides et refuse un contenu modifié | `JoseCrossCheckTest` |
| Transaction EIP-1559 avec signature externe | Flux 3 | `Eip1559VectorsTest`, `LocalNodeTransferIT` |

```mermaid
sequenceDiagram
    participant T as pytest (tools/tests)
    participant PY as Python (tools/custody)
    participant JV as Java (ProofTool)
    participant CH as Chromium (page de preuve)

    T->>PY: signer le contenu
    PY-->>T: enveloppe
    T->>PY: vérifier
    T->>JV: vérifier
    T->>CH: vérifier
    Note over T: puis la même chose avec Java, puis avec Chromium, comme signataire
    T->>CH: créer un fichier de clé (mot de passe)
    CH-->>T: fichier de clé
    T->>PY: ouvrir le fichier, signer
    PY-->>T: enveloppe
    T->>JV: vérifier
    T->>CH: vérifier
```

## 9. Les règles, événement par événement

*Prouvé au lot 1.* Les règles sont dans un module à part (`custody-rules`), que les deux serveurs appellent. Il est pur : il reçoit des enveloppes et l'instant courant, et rend un résultat ou un refus codé.

```mermaid
flowchart LR
    subgraph ws["Serveur de workflows (lot 4)"]
        E1["Intention reçue"]
        E2["Validation ou rejet reçu"]
        E3["Annulation reçue"]
        E4["Affichage des tâches"]
    end
    subgraph gw["Passerelle (lot 3)"]
        E5["Version de configuration reçue"]
        E6["Dossier d'autorisation reçu"]
    end
    subgraph rules["custody-rules"]
        R1["admitIntent"]
        R2["admitValidation"]
        R3["admitCancellation"]
        R4["progress"]
        R5["ConfigChain.append"]
        R6["verifyDossier"]
    end
    E1 --> R1
    E2 --> R2
    E3 --> R3
    E4 --> R4
    E5 --> R5
    E6 --> R6
```

| Événement | Appel | Ce qui est fourni | Ce qui est rendu |
|---|---|---|---|
| La passerelle démarre | `ConfigChain.start` | L'ancre, la version initiale | La chaîne |
| Une version est proposée à la publication | `ConfigChain.append` | La version, ses approbations | La chaîne prolongée, ou un refus `CFG_*` |
| Une intention arrive | `TransactionRules.admitIntent` | La chaîne, l'intention, l'instant | Le contexte de la transaction (compte, réseau, workflow, créateur) |
| Une validation ou un rejet arrive | `openIntent`, puis `admitValidation` | Le contexte, les validations déjà admises, la candidate, l'instant | La validation admise, ou un refus `TX_*` |
| Le créateur annule | `openIntent`, puis `admitCancellation` | Le contexte, l'annulation | L'annulation admise |
| On veut savoir où en est une transaction | `progress` | Le contexte, les validations admises, l'instant | L'état et l'étape en cours |
| Un ordre d'envoi arrive à la passerelle | `verifyDossier` | La chaîne, le dossier complet, l'instant | Ce qu'il faut pour construire la transaction |

Depuis le lot 4, le serveur de workflows fait ces appels dans `Transactions` (une méthode par événement) et `Drafts` (`checkNext` au gel d'un brouillon, `checkApproval` à chaque approbation) ; la passerelle fait les siens dans `ConfigStore` et `ExecutionService`.

Le serveur de workflows applique donc les mêmes règles que la passerelle, avec le même code : il refuse tôt ce que la passerelle refuserait de toute façon, mais c'est le jugement de la passerelle qui fait foi.

Chaque appel est joué par les vecteurs de `protocol/vectors/config-chains.json` et `transactions.json` (`ConfigChainVectorsTest`, `TransactionVectorsTest`).

## 10. Du côté des écrans

*Prouvé aux lots 5 et 6 dans Chromium (`tools/tests/test_wallet.py`, `tools/tests/test_designer.py`).*

Les flux 4 à 6 disent ce qui s'échange. Cette section dit ce que font les deux applications autour de ces échanges : ce qu'elles lisent, auprès de qui, et ce qu'elles contrôlent avant d'afficher ou de faire signer.

### Au lancement

```mermaid
flowchart TB
    A["Chargement de la page"] --> B["Lit config.json : adresses du serveur de workflows et de la passerelle"]
    B --> C["Lit l'identité rangée dans IndexedDB"]
    C --> D{"Une clé est rangée ?"}
    D -- non --> E["Première connexion"]
    D -- oui --> F{"Une session est ouverte dans cet onglet ?"}
    F -- non --> G["Connexion"]
    F -- oui --> H["Pages de l'application"]
    B --> I["Lit la version courante auprès de la passerelle, puis toutes les cinq secondes"]
```

- Les adresses ne sont pas dans le code : la même construction sert en local, en test et au déploiement.
- Le concepteur ajoute une garde : tant que le serveur de workflows n'est pas initialisé, toute page renvoie à « Initialisation ».
- La session vit dans l'onglet (`sessionStorage`). Un refus `401` du serveur l'efface, et l'application revient à la connexion.
- Chaque application n'ouvre qu'à son rôle : le wallet aux utilisateurs, le concepteur aux administrateurs. Ce n'est qu'un aiguillage : c'est le serveur, puis la passerelle, qui refusent ce qu'un rôle ne permet pas.

### Valider une transaction dans le wallet

```mermaid
sequenceDiagram
    actor V as Valideur
    participant W as Wallet
    participant WS as Serveur de workflows
    participant GW as Passerelle

    V->>W: ouvre une tâche
    W->>WS: lit la transaction (intention, validations, résumé)
    W->>W: l'empreinte de l'intention reçue est celle de l'adresse de la page
    W->>GW: lit la version de configuration que cite l'intention
    W->>W: vérifie chaque signature avec les clés de cette version
    W->>V: affiche l'intention et le tableau des signatures
    V->>W: valide ou rejette
    W->>V: « Ce que vous allez signer » : résumé et texte exact
    V->>W: mot de passe
    W->>W: signe la validation (flux 1)
    W->>WS: validation signée
    WS-->>W: nouvel état
```

- Le compte, le destinataire et le montant affichés sont lus **dans l'intention signée**, pas dans le résumé que rend le serveur. Le résumé ne sert qu'à dire où en est la transaction.
- Si l'intention reçue n'a pas l'empreinte demandée, la page n'affiche qu'un refus. Si sa signature ne se vérifie pas, aucune action n'est proposée.
- Une validation ne cite (`prev`) que des validations vérifiées ici et qui portent sur cette transaction.
- Envoyer et annuler suivent le même chemin, avec un ordre d'envoi ou une annulation.
- La page se relit toutes les deux secondes, sauf pendant qu'une signature est proposée : rien ne bouge à l'écran pendant qu'on relit ce qu'on va signer.

### Créer une transaction

Le wallet ne propose que les comptes actifs dont la personne est initiatrice, d'après la version courante. L'intention cite l'empreinte de cette version, calculée par le navigateur sur ce que la passerelle a rendu. Le montant est saisi en ETH et signé en wei, en entiers ; la durée de validité est bornée par celle de la configuration. Adresse ou montant mal formés sont refusés avant toute signature.

### Composer, figer, approuver dans le concepteur

```mermaid
stateDiagram-v2
    [*] --> Redaction: nouveau brouillon, copie de la version courante
    Redaction --> Redaction: modifier, enregistrer
    Redaction --> Fige: figer (l'auteur signe la version complète)
    Fige --> Fige: approuver (un administrateur signe l'empreinte)
    Fige --> Publie: quorum atteint et passerelle d'accord
    Fige --> Obsolete: une autre version a été publiée
    Publie --> [*]
    Obsolete --> [*]

    Redaction: En cours de rédaction
    Fige: Figé, en attente d'approbation
    Publie: Publié
    Obsolete: Obsolète
```

- **En rédaction**, le brouillon est un document de travail non signé, gardé par le serveur : personnes, groupes, réseaux, comptes, workflows. Créer un compte demande au serveur une clé neuve dans le HSM (`POST /api/config/keys`) et inscrit l'adresse rendue.
- **Figer** compose la version complète : numéro d'ordre et empreinte de la version précédente sont pris à la passerelle à cet instant, pas au brouillon. L'auteur relit et signe. Le serveur applique les règles de `custody-rules` avant d'accepter : une version qu'elles refusent reste en rédaction, et l'écran affiche le code du refus.
- **Approuver** : l'écran relit la version signée, lit auprès de la passerelle la version qu'elle suit, vérifie la signature de l'auteur avec les clés de celle-ci (il doit en être administrateur), et affiche **ce qui change** de l'une à l'autre : personne ajoutée ou retirée, clé remplacée (avec l'identifiant de la nouvelle clé), quorum, groupe, compte, étapes d'un workflow. Chaque workflow modifié est aussi dessiné deux fois, avant et après, les briques changées surlignées ; les deux schémas sont tirés de ces deux mêmes versions, l'une vérifiée dans le navigateur, l'autre lue auprès de la passerelle. Il fait signer l'empreinte **calculée par le navigateur** sur cette version — pas celle qu'annonce le serveur. Sans signature vérifiée, le bouton n'existe pas.
- Les demandes d'enrôlement sont relues de la même façon : chacune doit être signée par la clé qu'elle présente, et l'identifiant de clé affiché est calculé sur place. Une demande qui ne se vérifie pas n'est pas proposée.
- La page d'un brouillon figé se relit toutes les deux secondes : chaque administrateur voit arriver les approbations des autres, puis la publication.

### Ce qui est relu, et auprès de qui

| Ce que l'écran affiche | Vient de | Contrôle fait par le navigateur |
|---|---|---|
| Version courante, chaîne des versions | Passerelle | L'empreinte de chaque version est recalculée |
| Intention, validations, ordre d'envoi, annulation | Serveur de workflows | Signature, contre les clés de la version citée ; empreinte ; rattachement à la transaction |
| Version figée d'un brouillon | Serveur de workflows | Signature de l'auteur, administrateur de la version qu'elle suit ; empreinte ; différences avec cette version, lue auprès de la passerelle |
| Demandes d'enrôlement | Serveur de workflows | Signature par la clé présentée ; identifiant de clé recalculé |
| Listes (tâches, historique, brouillons), états, journal | Serveur de workflows | Aucun : ce sont des aides à la navigation, sur lesquelles rien ne se signe |

La passerelle est le composant de confiance (`SECURITY.md`, section 2) : ce qu'elle rend n'est contrôlé que pour sa cohérence.
