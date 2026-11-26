# Frontend

Espace de travail Angular du prototype : les applications `wallet` (port 4200) et `designer` (port 4201), et la bibliothèque `shared` qu'elles partagent.

```bash
ng serve wallet              # http://localhost:4200
ng serve designer            # http://localhost:4201
ng test --watch=false        # tests des trois projets
ng build wallet              # construction dans dist/
npm run build:proof-harness  # page de preuve, pour les tests de tools/
```

Documentation : `../docs/CODE.md` (organisation du code), `../docs/ARCHITECTURE.md` (rôle de chaque application), `../docs/EXPLOITATION.md` (commandes).
