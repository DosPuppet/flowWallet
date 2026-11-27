# Scénario de démonstration

Écrit au lot 7 (26/11/2026). Ce document se suit pas à pas, sur un poste où l'installation est faite (`EXPLOITATION.md`, section 1). Tout se passe sur le poste : un nœud Ethereum local, aucun accès à Internet, aucun ETH réel.

Le scénario est celui du plan : deux administrateurs, `alice` et `albert` ; cinq utilisateurs, `bruno` (groupe A, il crée), `chloe` (groupe B), `david` et `emma` (groupe C), `fanny` (envoi) ; un compte ; le workflow A×1 → B×1 → C×2 → envoi. Une transaction demande donc cinq signatures de cinq personnes différentes.

Le test `tools/tests/test_run_local.py` joue les actes 1 à 3 automatiquement, sur la même commande de lancement.

## 1. Lancer

Depuis la racine du dépôt :

```bash
source ./env.sh
python tools/run_local.py start --demo
```

La première fois, la commande construit les serveurs et les applications (une à deux minutes), crée les secrets des services, lance le tout, met en place le jeu de démonstration et alimente le compte de 10 ETH de test. Elle écrit ensuite ce tableau, que `python tools/run_local.py status` redonne à tout moment :

| Personne | Rôle | Son poste | Son fichier de clé |
|---|---|---|---|
| alice | administrateur | `http://localhost:4201` (concepteur) | `var/demo/cles/alice.keyfile.json` |
| albert | administrateur | `http://localhost:4203` (concepteur) | `var/demo/cles/albert.keyfile.json` |
| bruno | utilisateur, groupe A | `http://localhost:4200` (wallet) | `var/demo/cles/bruno.keyfile.json` |
| chloe | utilisateur, groupe B | `http://localhost:4202` (wallet) | `var/demo/cles/chloe.keyfile.json` |
| david | utilisateur, groupe C | `http://localhost:4204` (wallet) | `var/demo/cles/david.keyfile.json` |
| emma | utilisateur, groupe C | `http://localhost:4206` (wallet) | `var/demo/cles/emma.keyfile.json` |
| fanny | utilisateur, envoi | `http://localhost:4208` (wallet) | `var/demo/cles/fanny.keyfile.json` |

Mot de passe de toutes ces clés : `Démonstration 2026`.

**Pourquoi sept adresses.** Le navigateur range la clé d'une personne par *origine* web, c'est-à-dire par adresse et par port. Servir la même application sur sept ports donne sept rangements séparés : un seul navigateur suffit, un onglet par personne, sans profils ni fenêtres privées. En exploitation réelle, chacun aurait son propre poste et il n'y aurait que deux adresses.

**Ces clés sont publiques** (elles sont dans le dépôt, sous `protocol/vectors/`). Elles ne servent qu'à la démonstration.

## 2. Installer chaque personne à son poste

À faire une fois ; le navigateur garde ensuite les clés.

Pour chacune des sept personnes, ouvrir son adresse dans un onglet. La page « Première connexion » s'affiche.

1. Vérifier l'encadré « Contrôle du navigateur » : trois lignes cochées.
2. Sous « Vous avez déjà un fichier de clé ? » : saisir l'identifiant (par exemple `bruno`), choisir le fichier de clé de la personne, saisir le mot de passe, puis « Importer ce fichier ».
3. La page « Connexion » s'ouvre : saisir le mot de passe, « Se connecter ».

Le bandeau affiche alors le nom de la personne, et le pied de page « Configuration courante : version 1 ».

Depuis un navigateur Windows sur un poste WSL, les fichiers de clé se trouvent sous `\\wsl.localhost\<distribution>\…\var\demo\cles` ; la commande `status` écrit le chemin exact.

Ce qu'il y a à voir : le wallet de `bruno` propose « Nouvelle transaction » avec un compte ; celui de `chloe` dit qu'elle n'est initiatrice d'aucun compte. Si `alice` tente de se connecter à un wallet, elle est refusée : « Le wallet est réservé aux utilisateurs ».

## 3. Acte 1 — un transfert, cinq signatures

Le destinataire proposé est un compte de départ du nœud local : `0x70997970c51812dc3a010c7d01b50e0d17dc79c8`. Son solde avant :

```bash
python tools/run_local.py balance 0x70997970c51812dc3a010c7d01b50e0d17dc79c8     # 10000 ETH
```

| Qui | Où | Quoi |
|---|---|---|
| bruno | « Nouvelle transaction » | Destinataire, montant `0,25`, « Relire avant de signer ». Le panneau « Ce que vous allez signer » montre le résumé, puis, en dépliant « Contenu exact qui sera signé », le texte signé. Mot de passe, « Signer et créer la transaction ». L'état devient « En attente de validation (étape 1/2) » |
| chloe | « Mes tâches » | La tâche apparaît en deux secondes. L'ouvrir : le tableau « Signatures » montre l'intention de bruno, « ✓ signature vérifiée ». « Valider l'étape 1 », mot de passe, « Signer la validation » |
| david | « Mes tâches » | « Valider l'étape 2 ». L'état reste « étape 2/2 » : il faut deux validations |
| emma | « Mes tâches » | « Valider l'étape 2 ». L'état devient « Validée, prête à envoyer » |
| fanny | « Mes tâches » | « Envoyer la transaction », « Signer l'ordre d'envoi ». L'état devient « Confirmée » en quelques secondes, avec l'identifiant de la transaction sur le réseau |

Constater le transfert sur le nœud :

```bash
python tools/run_local.py balance 0x70997970c51812dc3a010c7d01b50e0d17dc79c8     # 10000,25 ETH
```

À relever pendant l'acte :

- avant l'étape 1, `david` n'a aucune tâche : les étapes sont ordonnées ;
- `bruno` n'a jamais de tâche de validation sur sa propre transaction ;
- le mot de passe est redemandé à chaque signature ;
- le tableau « Signatures » de `fanny` montre cinq lignes vérifiées par son navigateur, pas par le serveur.

## 4. Acte 2 — un rejet

`bruno` crée une transaction de `0,1`. `chloe` l'ouvre, saisit un commentaire, « Rejeter », « Signer le rejet ». L'état devient « Rejetée » ; plus personne n'a de tâche sur cette transaction, et aucun ETH ne bouge.

## 5. Acte 3 — une expiration

`bruno` crée une transaction en choisissant « Validité : 1 minute ». Personne ne valide. Au bout d'une minute, la tâche disparaît chez `chloe`, et l'historique de `bruno` affiche « Expirée ».

## 6. Acte 4 — une annulation

`bruno` crée une transaction, puis l'ouvre depuis « Historique » : « Annuler la transaction », « Signer l'annulation ». L'état devient « Annulée ».

## 7. Acte 5 — changer la règle, à deux administrateurs

| Qui | Où | Quoi |
|---|---|---|
| alice | Concepteur, « Accueil » | « Nouveau brouillon à partir de la version courante ». Dans « Workflows », le schéma montre la chaîne en briques : Création → Étape 1 → Étape 2 → Envoi → Passerelle. Dans la brique « Étape 2 · validation » (Groupe C), passer le quorum de 2 à 1 : la ligne sous le schéma passe à « 4 signatures ». En bas de page : « Figer et signer », relire, « Signer et figer cette version » |
| alice | Même page | La version figée s'affiche avec « ✓ signature de l'auteur vérifiée » et « Ce qui change par rapport à la version 1 » : une seule ligne, le workflow, puis ses deux schémas, version 1 et version 2, où seule la brique de l'étape 2 est surlignée. « Approuver cette version », « Signer mon approbation ». Approbations : 1 sur 2 — rien n'est publié |
| albert | Concepteur, « Accueil » | « À approuver » : ouvrir le brouillon. Relire ce qui change, « Approuver cette version », « Signer mon approbation ». L'état devient « Publié » |

Dans tous les onglets, le pied de page passe à « version 2 » en quelques secondes. Refaire un transfert : après `chloe`, la seule validation de `david` suffit, et `emma` n'a plus de tâche.

Pour composer un workflow à la main, sans rien publier : dans un brouillon, glisser un groupe de la palette « Briques » sur un « + » du schéma insère une étape à cet endroit ; le déposer sur une brique en change le groupe ; une étape se déplace par sa poignée ⠿, ou par ses flèches. Un quorum plus grand que le groupe s'affiche en orange. Un brouillon que l'on ne fige pas ne change rien.

« Versions » (concepteur) montre la chaîne : l'ancre, puis les versions 0, 1 et 2 ; « Journal », ce que chacun a tenté.

## 8. Ce que le prototype refuse

Quelques essais qui montrent les règles :

| Essai | Résultat |
|---|---|
| Un mot de passe faux au moment de signer | « Mot de passe incorrect » ; rien n'est signé |
| `alice` approuve seule une version | Elle reste « Figée » ; la configuration courante ne change pas |
| Dans un brouillon, retirer le groupe « Envoi » alors que le workflow le cite, puis figer | Refus `CFG_UNKNOWN_REFERENCE` ; le brouillon reste en rédaction |
| Un montant supérieur au solde du compte (par exemple `50`) | Toutes les signatures se font ; à l'envoi, la passerelle refuse (`GW_INSUFFICIENT_BALANCE`) et rien n'est signé par le HSM. La transaction reste « Validée, prête à envoyer » : `bruno` peut l'annuler, ou l'on alimente le compte et `fanny` renvoie |

Les cas où c'est le *serveur* qui triche (montant maquillé, clé substituée, empreinte fausse) ne se jouent pas à la main : ils sont dans `tools/tests/test_wallet.py` et `tools/tests/test_designer.py` (`SECURITY.md`, section 3).

## 9. Arrêter, reprendre, repartir de zéro

```bash
python tools/run_local.py stop          # arrête tout ; les données restent sous var/
python tools/run_local.py start         # reprend où l'on en était : chaîne locale, clés du HSM, bases, historique
python tools/run_local.py reset --yes   # arrête tout et efface les données locales
```

Après un `reset`, les clés que les navigateurs gardent ne correspondent plus à rien d'inscrit — sauf celles du jeu de démonstration, qui sont toujours les mêmes : après `start --demo`, chacun se reconnecte à son poste avec son mot de passe, sans réimporter.

Alimenter une autre adresse du nœud local, ou le compte s'il est vide :

```bash
python tools/run_local.py fund <adresse> 5      # 5 ETH de test
```

## 10. Variante : la mise en service à l'écran

Sans `--demo`, rien n'est préparé : les administrateurs créent leur clé dans le concepteur, signent la version initiale, et l'exploitant inscrit son empreinte comme ancre de la passerelle.

```bash
python tools/run_local.py reset --yes
python tools/run_local.py start --designers 2 --wallets 5
```

La commande dit quoi faire ensuite ; la suite complète est dans `EXPLOITATION.md`, « Mise en service à l'écran », et le compte créé à l'écran s'alimente par `python tools/run_local.py fund <adresse>`.
