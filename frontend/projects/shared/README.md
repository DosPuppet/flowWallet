# Bibliothèque partagée

Commune au wallet et au concepteur :

- `src/lib/crypto` — enveloppe signée, lecture JSON stricte, fichier de clé ; WebCrypto seulement, sans Angular ;
- `src/lib/protocol` — types des contenus signés ;
- `src/lib/ui` — composants communs.

Les applications l'importent par son nom (`from 'shared'`), directement depuis les sources.

Documentation : `../../../docs/PROTOCOL.md` (format des objets), `../../../docs/CODE.md` (rôle de chaque fichier).
