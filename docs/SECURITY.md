# Sécurité — modèle de menace

Écrite au lot 0, mise à jour aux lots 1 à 7 (26/11/2026). Elle est complétée à chaque lot : un contrôle n'y est déclaré « en place » que lorsqu'un test le prouve.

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
| Appeler le HSM directement | Aucune dépendance ni jeton menant au HSM ; la construction l'interdit ; le HSM refuse tout appel sans jeton | En place (lots 0 et 2) : `HSM_UNAUTHORIZED`. Le jeton n'est remis qu'à la passerelle (lot 3) |
| Publier une configuration de son cru | Chaîne depuis l'ancre, approbations du quorum des administrateurs de la version précédente | Règles en place (lot 1) : `CFG_*`. Ancre inscrite dans la passerelle : lot 3 |
| Publier une configuration piégée (un administrateur dans un groupe, une clé pour deux personnes, un workflow qu'une seule personne peut dérouler) | Règles de publication | En place (lot 1) : `CFG_ADMIN_IN_GROUP`, `CFG_KEY_SHARED`, `CFG_WORKFLOW_UNSATISFIABLE` |
| Figer les applications sur une ancienne configuration | Les applications lisent la version courante auprès de la passerelle, en recalculent l'empreinte, et l'affichent en permanence | En place (lots 3, 5 et 6) |
| Effacer la trace d'une exécution pour la rejouer | La base de la passerelle est un autre serveur PostgreSQL que la sienne ; une intention déjà exécutée n'est jamais rejugée | En place (lot 3), avec la limite 7 |
| Faire exécuter deux fois la même intention, ou deux dossiers en même temps sur un compte | Une exécution par intention ; une à la fois par compte, sous verrou | En place (lot 3) : `GW_EXECUTION_PENDING` |
| Faire publier une version dont un compte a une adresse étrangère au HSM | La passerelle compare l'adresse du compte à celle de sa clé dans le HSM | En place (lot 3) : `GW_ACCOUNT_KEY_MISMATCH` |
| Abuser du jeton de la passerelle | Le jeton ne permet que de présenter des objets signés, créer des clés inutilisées et relever les frais d'une transaction déjà autorisée, sous les plafonds | En place (lot 3) |

### Ce que le serveur de workflows fait lui-même (lot 4)

Le serveur n'est pas de confiance, mais il applique tout de même les règles : il refuse tôt ce que la passerelle refuserait, et il protège les personnes les unes des autres.

| Menace | Mesure | État |
|---|---|---|
| Se connecter sous le nom d'un autre | Connexion par défi signé, vérifiée avec les clés de la version courante ; défi à usage unique, lié à l'adresse du serveur | En place (lot 4) : `ENV_KEY_UNKNOWN`, `API_CHALLENGE_INVALID`, `API_LOGIN_AUDIENCE` |
| Présenter l'objet signé par un autre | Tout objet présenté doit être signé par la personne connectée | En place (lot 4) : `API_SIGNER_MISMATCH` |
| Vol d'un jeton de session ou d'un code d'invitation dans la base | Seules leurs empreintes sont gardées | En place (lot 4) |
| Un utilisateur touche à la configuration, un administrateur aux transactions | Rôle tiré de la version courante ; la session tombe si la personne en est retirée | En place (lot 4) : `API_FORBIDDEN` |
| S'enrôler sans y être invité, ou sous le nom d'un autre | Code d'invitation à usage unique, pour une personne ; la demande est signée par la clé qu'elle présente | En place (lot 4) : `API_INVITATION_INVALID` |
| Initialiser le système à la place des administrateurs | Code d'initialisation, puis ancre inscrite à la main dans la passerelle | En place (lot 4) : `API_BOOTSTRAP_CODE`, `CFG_ANCHOR_MISMATCH` |
| Appel depuis une page web tierce | Seules les origines des deux applications sont admises | En place (lot 4) |

Une session volée permet de lire, pas d'agir : agir demande la clé de la personne.

### Ce que les applications contrôlent elles-mêmes (lots 5 et 6)

La passerelle arrête un dossier faux. Mais une personne honnête ne doit pas non plus être amenée à signer autre chose que ce qu'elle croit : c'est aux écrans de l'empêcher. Chaque ligne est prouvée dans Chromium, en réécrivant les réponses du serveur à l'entrée du navigateur.

| Tentative du serveur | Ce qui l'arrête | État |
|---|---|---|
| Montrer un petit montant pour faire valider un gros | Compte, destinataire et montant affichés sont lus dans l'intention signée, pas dans le résumé du serveur | En place (lot 5) |
| Rendre une autre intention que celle demandée | L'empreinte de l'intention reçue doit être celle de l'adresse de la page ; sinon rien n'est affiché | En place (lot 5) |
| Présenter une intention dont la signature est fausse | Signature vérifiée avec les clés de la version citée, lue auprès de la passerelle ; sans elle, aucune action n'est proposée | En place (lot 5) |
| Glisser une validation fausse, ou d'une autre transaction, parmi celles que cite la suivante | Seules les validations vérifiées et rattachées à cette transaction sont citées | En place (lot 5) ; la passerelle le recontrôle de toute façon |
| Faire signer un contenu différent de celui qui est affiché | Le panneau de signature affiche les octets qu'il signe ; ils sont composés dans le navigateur | En place (lot 5) |
| Annoncer une empreinte pour faire approuver une autre version | L'approbation porte sur l'empreinte calculée par le navigateur sur la version affichée | En place (lot 6) |
| Faire approuver une version que son auteur n'a pas signée | Signature de l'auteur vérifiée avec les clés de la version précédente ; sans elle, pas de bouton | En place (lot 6) |
| Noyer une clé remplacée dans une version par ailleurs anodine | L'écran d'approbation liste ce qui change par rapport à la version précédente, clés comprises | En place (lot 6) |
| Afficher l'identifiant d'une clé et en faire inscrire une autre | Personne, clés et identifiants de clé sont relus dans la demande d'enrôlement signée ; l'identifiant est calculé sur place | En place (lot 6) |
| Présenter une demande d'enrôlement fabriquée | Une demande non signée par la clé qu'elle présente n'est pas proposée. Une demande entièrement fabriquée, avec sa propre clé, n'est arrêtée que par la comparaison de l'identifiant de clé entre l'administrateur et la personne (limite 20) | En place (lot 6) |

## 4. Clé d'une personne

| Menace | Mesure | État |
|---|---|---|
| Vol du fichier de clé ou de la base du navigateur | Clé chiffrée en AES-256-GCM sous une clé dérivée du mot de passe (PBKDF2, 600 000 itérations au moins). Le navigateur ne garde que ce fichier chiffré (IndexedDB) | En place (lots 0 et 5) |
| Fichier affaibli (peu d'itérations) | Refusé à la lecture | En place (lot 0) : `KEYFILE_WEAK_KDF` |
| Fichier altéré ou champs échangés | Chiffrement authentifié ; champs en clair liés au chiffré | En place (lot 0) : `KEYFILE_DECRYPT` |
| Extraction de la clé par un script de la page | Clé importée non extractible ; en clair le temps d'une signature seulement ; jamais gardée déverrouillée entre deux signatures | En place (lots 0 et 5) |
| Signature à l'insu de la personne | Mot de passe redemandé à chaque signature ; l'écran affiche les octets signés ; un mot de passe faux ne signe rien | En place (lot 5) |
| Perte de la clé avec le navigateur | Export du fichier de clé obligatoire à la création : on ne peut pas continuer sans l'avoir téléchargé ; le même fichier s'importe dans un autre navigateur | En place (lot 5) |
| Usage de la clé d'une application dans l'autre | Wallet et concepteur sont deux origines : chacun a son rangement | En place (lot 5) |

## 5. HSM simulé

| Menace | Mesure | État |
|---|---|---|
| Appel par un autre que la passerelle | Jeton exigé sur tout chemin sauf le point d'état ; comparé en temps constant ; accepté dans l'en-tête seulement ; refus consigné | En place (lot 2) |
| Sortie d'une clé par l'interface | Trois opérations seulement : ni export, ni import, ni suppression, ni liste. Aucune méthode du code ne rend une clé privée hors du service | En place (lot 2) : `HsmApiTest`, `KeyVaultTest` |
| Vol du fichier des clés | Chaque clé privée chiffrée en AES-256-GCM sous une clé maîtresse qui n'est pas sur le disque avec lui | En place (lot 2) |
| Fichier des clés retouché (clé remplacée, entrées échangées) | Chiffrement authentifié ; référence et clé publique liées au chiffré ; tout est revérifié au démarrage | En place (lot 2) : le service ne démarre pas |
| Démarrage sur de mauvais secrets | Pas de valeur par défaut ; service arrêté si le jeton ou la clé maîtresse manque, est mal formé, ou ne déchiffre pas le magasin | En place (lot 2) |
| Signature sans trace | Ligne de journal forcée sur le disque avant la signature ; si elle ne peut pas être écrite, pas de signature | En place (lot 2) |
| Journal retouché | Lignes chaînées par leur empreinte, chaîne vérifiée au démarrage | En place (lot 2), avec la limite 11 |
| Clé révélée par un aléa défaillant | Signature déterministe (RFC 6979) | En place (lot 2) |
| Fuite d'un secret dans les traces | Ni le jeton ni la clé maîtresse ne sont écrits, y compris dans les messages d'erreur de démarrage | En place (lot 2) |

Ce que le HSM simulé ne fait pas, par conception : il ne vérifie aucune règle. Qui détient le jeton fait signer ce qu'il veut. Toute la valeur du dispositif tient donc à ce que la passerelle soit seule à le détenir et vérifie tout avant d'appeler.

## 6. Signature de la transaction

| Menace | Mesure | État |
|---|---|---|
| Signature du HSM attribuée à un autre compte | L'adresse retrouvée à partir de la signature doit être celle du compte, avant toute diffusion | En place (lot 0) : `SignatureAssembler` |
| Transaction refusée ou malléable (forme haute de `s`) | `s` ramené à sa forme basse | En place (lot 0) |
| Transaction différente de l'intention | La passerelle construit la transaction à partir de l'intention approuvée ; ni le navigateur ni le serveur de workflows ne la fournissent | En place (lot 3) |
| Frais abusifs | Plafonds de la configuration courante, y compris pour un remplacement | En place (lot 3) : `GW_FEE_ABOVE_CAP` |
| Double dépense après un arrêt brutal | Chaque étape est enregistrée avant la suivante ; la reprise diffuse la transaction enregistrée, sans en signer une autre | En place (lot 3) |

## 7. Limites connues du prototype

1. **Le code du wallet est servi par un serveur.** Un serveur web compromis peut livrer un code qui vole le mot de passe. La YubiKey réduit ce risque dans la cible.
2. **Le HSM est simulé** : la clé est dans un logiciel. Elle est chiffrée sur le disque, mais en clair dans la mémoire du service le temps d'une signature, et la clé maîtresse est dans son environnement : qui lit la mémoire ou l'environnement du processus a les clés.
3. **La passerelle est un composant de confiance.**
4. **Un rejet est appliqué par le serveur** : un serveur compromis pourrait l'ignorer si le quorum est atteint par d'autres. Il en va de même de l'**annulation** par le créateur : le serveur peut ne pas la transmettre. La passerelle refuse un dossier qui contient un rejet, mais ne peut pas savoir qu'on lui en a retiré un.
5. **La clé d'un utilisateur est liée à un navigateur** ; fichier d'export et mot de passe perdus, il faut un nouvel enrôlement.
6. **Jetons de service statiques** entre les serveurs ; TLS mutuel plus tard.
7. **Le cloisonnement réseau n'est pas prouvé en local** : il repose sur les jetons, jusqu'au lot de déploiement.
8. **Réseau local ou de test uniquement.**

S'y ajoutent, au lot 0 :

9. *(Levée aux lots 5 et 6 : les écrans existent et affichent ce qui est signé.)*
10. **Les clés de `protocol/vectors/` sont publiques.** Elles ne servent qu'aux tests et ne doivent jamais être inscrites dans une configuration réelle ni recevoir de fonds.

S'y ajoutent, au lot 2 :

11. **La fin du journal du HSM n'est pas protégée.** Une ligne retouchée ou retirée au milieu casse la chaîne ; la dernière ligne, elle, peut être retouchée, et la fin du journal coupée, sans que cela se voie. Il y faudrait un témoin gardé hors de la machine.
12. **Pas de sauvegarde ni de rotation.** Le fichier des clés perdu, ou la clé maîtresse perdue, les clés des comptes le sont aussi ; la clé maîtresse et le jeton ne se changent pas sans intervention manuelle.
13. **Les appels refusés sont consignés** : un appelant local sans jeton peut faire grossir le journal. Sans conséquence tant que le service n'écoute que sur `127.0.0.1`.

S'y ajoutent, au lot 3 :

14. **Une seule confirmation.** Une exécution est tenue pour confirmée dès le premier bloc ; sur un réseau public, une réorganisation de la chaîne pourrait la défaire.
15. **La base locale PostgreSQL accepte toute connexion venue du poste.** En local, « accessible à la passerelle seule » tient à ce qu'elle seule connaît le port et le dossier de sa base ; le vrai cloisonnement vient avec le déploiement.
16. **Qui détient le jeton de la passerelle peut créer des clés dans le HSM** et faire grossir son magasin. Ces clés ne servent à rien sans une version de configuration approuvée.

S'y ajoutent, au lot 4 :

17. **Le serveur de workflows tourne en un seul exemplaire** : ses opérations s'excluent par un verrou en mémoire, pas par la base.
18. **Toute personne connectée voit toutes les transactions** et le journal du serveur. Le cloisonnement de la lecture par groupe n'est pas dans le périmètre.
19. **Le code d'initialisation est un secret d'exploitation statique.** Il ne sert plus une fois la configuration initialisée, mais reste dans l'environnement du service.
20. **L'enrôlement ne prouve que la possession de la clé.** Que la clé soit bien celle de la personne se vérifie hors du système, entre elle et un administrateur (identifiant de clé).
21. **Les sessions sont de simples jetons au porteur**, sans lien avec le navigateur ; huit heures par défaut.

S'y ajoutent, aux lots 5 et 6 :

22. **Les listes et les états viennent du serveur sans contrôle.** Un serveur compromis peut cacher une tâche, ou afficher « Confirmée » pour une transaction qui ne l'est pas : le wallet n'interroge pas la blockchain. Il ne peut rien faire signer par ce moyen, mais il peut tromper sur l'avancement.
23. **Le destinataire n'est contrôlé par personne d'autre que les valideurs.** Aucune liste d'adresses autorisées : l'écran montre l'adresse entière, à eux de la reconnaître.
24. **Le mot de passe d'une clé n'est soumis qu'à une longueur minimale** (huit caractères). Le fichier de clé volé, sa résistance tient à ce mot de passe et au coût de la dérivation.
25. **Aucune politique de sécurité du contenu (CSP) n'est posée** sur les deux applications, et le jeton de session est lisible par un script de la page (`sessionStorage`). Un script injecté pourrait lire la session, pas la clé ; il pourrait aussi modifier ce que l'écran affiche, ce qui ramène à la limite 1.
26. **Pendant l'initialisation**, la version initiale signée et le code d'initialisation restent dans l'onglet de l'administrateur (`sessionStorage`) jusqu'à l'accord de la passerelle.
27. **Une seule clé par personne à l'écran.** Le protocole en admet plusieurs ; les écrans n'en créent et n'en inscrivent qu'une, et ne savent pas remplacer la clé d'une personne déjà inscrite autrement qu'en la retirant puis en la réinscrivant.

S'y ajoutent, au lot 7, pour la version locale lancée en une commande :

28. **Les secrets des services sont en clair sur le disque du poste** (`var/run/secrets.json`, lisible de son seul propriétaire), et dans l'environnement des processus. Chaque service ne reçoit que les siens, mais qui a le compte de l'utilisateur du poste les a tous : c'est un rangement de démonstration.
29. **La chaîne locale ne protège rien.** Le nœud local n'exige aucune authentification : tout programme du poste peut y changer un solde ou miner un bloc, et ses comptes de départ ont des clés connues de tous. Elle sert à constater qu'une transaction signée est acceptée, pas à garder des fonds.
30. **Avec le jeu de démonstration, l'ancre ne passe par aucun canal séparé** : c'est l'outillage qui signe la version initiale, avec des clés publiques, et qui donne son empreinte à la passerelle. La séparation entre l'administrateur qui signe et l'exploitant qui inscrit l'ancre ne se joue que dans la mise en service à l'écran (`run_local.py anchor`).
31. **Plusieurs postes sur un même poste.** Les serveurs admettent une origine par poste lancé ; toutes sont sur `localhost`, donc à la portée de tout programme du poste. Le cloisonnement entre personnes tient ici à la séparation des origines par le navigateur, pas à des machines distinctes.

