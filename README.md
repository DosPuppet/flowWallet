# flowWallet

Prototype de conservation d'actifs numériques : des validations en quorums ordonnés que le serveur ne peut pas fabriquer, et une signature de transaction qui n'a lieu qu'après vérification des règles.

Cinq briques :

- `wallet` — application web pour créer, valider, rejeter et envoyer une transaction ;
- `designer` — application web pour définir utilisateurs, groupes, workflows et comptes ;
- `workflow-server` — serveur qui orchestre, sans pouvoir fabriquer une validation ni faire signer ;
- `signing-gateway` — serveur qui vérifie règles et validations, seul à appeler le HSM ;
- `hsm-simulator` — serveur qui fait office de HSM.

Réseau local ou de test uniquement. Le HSM est simulé.

## État

Lot 0 terminé (26/11/2026) : squelettes des cinq briques, protocole écrit, schémas, vecteurs de test, et preuves que Java, TypeScript (dans Chromium) et Python signent et vérifient les mêmes objets. Les règles métier et les écrans viennent aux lots 1 à 7.

## Où lire quoi

| Document | Contenu |
|---|---|
| [PLAN-PROTOTYPE.md](PLAN-PROTOTYPE.md) | Le plan : principes, règles, lots |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Les composants et ce que chacun contient |
| [docs/FLUX.md](docs/FLUX.md) | Workflows, flux et échanges entre composants |
| [docs/PROTOCOL.md](docs/PROTOCOL.md) | Les objets signés : format, vérification, chaînage |
| [docs/CODE.md](docs/CODE.md) | L'organisation du code et ses conventions |
| [docs/SECURITY.md](docs/SECURITY.md) | Le modèle de menace et les limites connues |
| [docs/EXPLOITATION.md](docs/EXPLOITATION.md) | Installer, construire, tester, lancer |
| [docs/DECISIONS.md](docs/DECISIONS.md) | Versions figées, vérifications, choix et écarts |

## En bref

```bash
source ./env.sh
(cd backend && ./mvnw verify)
(cd frontend && ng test --watch=false && ng build wallet && ng build designer)
pytest tools
```

Le détail est dans [docs/EXPLOITATION.md](docs/EXPLOITATION.md).
