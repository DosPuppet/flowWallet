# Sécurité — modèle de menace

Écrite au lot 0, mise à jour au lot 1 (26/11/2026). Elle est complétée à chaque lot : un contrôle n'y est déclaré « en place » que lorsqu'un test le prouve.

## 1. Ce que l'on protège

| Bien | Atteinte redoutée |
|---|---|
| Les fonds des comptes | Une transaction que les personnes habilitées n'ont pas toutes approuvée |
| Les clés des comptes (HSM) | Leur sortie du HSM, ou leur usage sans dossier d'autorisation complet |
| Les clés des personnes | Leur vol, ou une signature que la personne n'a pas voulue |
| La configuration (qui peut quoi) | Une modification que les administrateurs n'ont pas approuvée, ou le maintien d'une ancienne version |
| La trace des opérations | L'effacement d'une exécution, qui permettrait de la rejouer |

## 2. Hypothèses de confiance

| Composant | Hypothèse |
|---|---|
| Navigateur de chaque personne | Sain au moment où elle signe |
| Serveur de workflows | **Non fiable** : le protocole doit tenir s'il est compromis |
| Passerelle de signature | Fiable : c'est le composant de confiance du prototype |
| HSM | Fiable pour garder les clés ; il ne juge pas ce qu'il signe |
| Nœud Ethereum | Non fiable pour la sécurité des fonds ; fiable pour la disponibilité |

## 3. Ce qu'un serveur de workflows compromis peut tenter

| Tentative | Ce qui l'arrête | État |
|---|---|---|
| Fabriquer une validation | Il n'a aucune clé ; chaque signature est vérifiée avec les clés de la configuration | En place (lots 0 et 1) : `ENV_KEY_UNKNOWN`, `TX_SIGNER_UNKNOWN` |
| Présenter un objet d'un type pour un autre (une connexion comme validation) | Type dans le contenu et dans l'en-tête protégé de chaque signature ; type attendu contrôlé | En place (lot 0) : `ENV_TYPE_MISMATCH`, `ENV_TYPE_UNEXPECTED` |
| Modifier une intention après les validations | Toute modification du contenu invalide la signature et change l'empreinte que citent les validations | En place (lots 0 et 1) : `ENV_SIG_INVALID`, `TX_VALIDATION_WRONG_INTENT` |
| Recoller la signature d'un objet sur un autre | La signature porte sur le contenu exact | En place (lot 0) : `ENV_SIG_INVALID` |
| Rejouer une validation sur une autre transaction | La validation cite l'empreinte de l'intention | En place (lot 1) : `TX_VALIDATION_WRONG_INTENT` |
| Sauter une étape ou en changer l'ordre | Chaque validation cite les validations de l'étape précédente | En place (lot 1) : `TX_STEP_ORDER`, `TX_QUORUM_NOT_MET` |
| Faire le quorum avec une seule personne, ou avec le créateur | Créateur, valideurs et expéditeur tous distincts, par personne et par clé | En place (lot 1) : `TX_CREATOR_VALIDATES`, `TX_CREATOR_SENDS`, `TX_PERSON_REPEATED` |
| Passer outre un rejet en présentant quand même le dossier | Un rejet dans le dossier le fait refuser | En place (lot 1) : `TX_REJECTED` — mais voir la limite 4 : le serveur peut retirer le rejet du dossier |
| Faire exécuter une transaction selon d'anciennes règles | Le compte, le workflow, les groupes et les clés doivent être identiques dans la version courante | En place (lot 1) : `TX_CONFIG_CHANGED_*` |
| Faire vivre une intention au-delà de sa durée | Expiration, durée de vie maximale, date de création crédible | En place (lot 1) : `TX_INTENT_EXPIRED`, `TX_INTENT_LIFETIME`, `TX_INTENT_NOT_YET_VALID` |
| Faire signer par une clé non inscrite | La clé de vérification vient de la configuration, jamais de l'objet | En place (lot 0) : `ENV_KEY_UNKNOWN` |
| Exploiter deux lectures différentes d'un même texte | JSON strict, base64url strict, trois analyseurs accordés par des vecteurs communs | En place (lot 0) |
| Appeler le HSM directement | Aucune dépendance ni jeton menant au HSM ; la construction l'interdit | Dépendances : en place (lot 0). Jetons : lots 2 et 3 |
| Publier une configuration de son cru | Chaîne depuis l'ancre, approbations du quorum des administrateurs de la version précédente | Règles en place (lot 1) : `CFG_*`. Ancre inscrite dans la passerelle : lot 3 |
| Publier une configuration piégée (un administrateur dans un groupe, une clé pour deux personnes, un workflow qu'une seule personne peut dérouler) | Règles de publication | En place (lot 1) : `CFG_ADMIN_IN_GROUP`, `CFG_KEY_SHARED`, `CFG_WORKFLOW_UNSATISFIABLE` |
| Figer les applications sur une ancienne configuration | Les applications lisent la version courante auprès de la passerelle | Lots 3, 5, 6 |
| Effacer la trace d'une exécution pour la rejouer | La base de la passerelle n'est accessible qu'à elle | Lot 3 |

## 4. Clé d'une personne

| Menace | Mesure | État |
|---|---|---|
| Vol du fichier de clé ou de la base du navigateur | Clé chiffrée en AES-256-GCM sous une clé dérivée du mot de passe (PBKDF2, 600 000 itérations au moins) | Format en place (lot 0) |
| Fichier affaibli (peu d'itérations) | Refusé à la lecture | En place (lot 0) : `KEYFILE_WEAK_KDF` |
| Fichier altéré ou champs échangés | Chiffrement authentifié ; champs en clair liés au chiffré | En place (lot 0) : `KEYFILE_DECRYPT` |
| Extraction de la clé par un script de la page | Clé importée non extractible ; en clair le temps d'une signature seulement | Bibliothèque en place (lot 0) ; écrans au lot 5 |
| Signature à l'insu de la personne | Mot de passe redemandé à chaque signature ; l'écran affiche les octets signés | Lot 5 |

## 5. Signature de la transaction

| Menace | Mesure | État |
|---|---|---|
| Signature du HSM attribuée à un autre compte | L'adresse retrouvée à partir de la signature doit être celle du compte, avant toute diffusion | En place (lot 0) : `SignatureAssembler` |
| Transaction refusée ou malléable (forme haute de `s`) | `s` ramené à sa forme basse | En place (lot 0) |
| Transaction différente de l'intention | La passerelle construit la transaction à partir de l'intention approuvée ; ni le navigateur ni le serveur de workflows ne la fournissent | Lot 3 |

## 6. Limites connues du prototype

1. **Le code du wallet est servi par un serveur.** Un serveur web compromis peut livrer un code qui vole le mot de passe. La YubiKey réduit ce risque dans la cible.
2. **Le HSM est simulé** : la clé est dans un logiciel.
3. **La passerelle est un composant de confiance.**
4. **Un rejet est appliqué par le serveur** : un serveur compromis pourrait l'ignorer si le quorum est atteint par d'autres. Il en va de même de l'**annulation** par le créateur : le serveur peut ne pas la transmettre. La passerelle refuse un dossier qui contient un rejet, mais ne peut pas savoir qu'on lui en a retiré un.
5. **La clé d'un utilisateur est liée à un navigateur** ; fichier d'export et mot de passe perdus, il faut un nouvel enrôlement.
6. **Jetons de service statiques** entre les serveurs ; TLS mutuel plus tard.
7. **Le cloisonnement réseau n'est pas prouvé en local** : il repose sur les jetons, jusqu'au lot de déploiement.
8. **Réseau local ou de test uniquement.**

S'y ajoutent, au lot 0 :

9. **Les serveurs n'ont encore ni authentification ni règle métier** : ce sont des squelettes qui ne répondent que sur leur point d'état. Les règles existent (lot 1) mais aucun serveur ne les appelle encore.
10. **Les clés de `protocol/vectors/` sont publiques.** Elles ne servent qu'aux tests et ne doivent jamais être inscrites dans une configuration réelle ni recevoir de fonds.
