/**
 * Rangement de la clé dans le navigateur (IndexedDB).
 *
 * Ce qui est rangé est le fichier de clé lui-même, c'est-à-dire la clé privée **chiffrée** par le
 * mot de passe de la personne (docs/PROTOCOL.md, section 8), avec l'identifiant de la personne.
 * La clé en clair n'est jamais écrite : elle n'existe que le temps d'une signature.
 *
 * Le rangement est propre à l'origine web : le wallet et le concepteur, servis depuis deux
 * origines, ont chacun le leur. Un navigateur ne garde qu'une identité par application.
 */
import { Bytes, utf8 } from './bytes';

/** Ce que le navigateur garde d'une personne. */
export interface StoredIdentity {
  /** Identifiant de la personne dans la configuration. */
  personId: string;
  /** Texte du fichier de clé chiffré. */
  file: string;
}

const DATABASE = 'flowwallet';
const STORE = 'identity';
const KEY = 'current';

function open(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open(DATABASE, 1);
    request.onupgradeneeded = () => request.result.createObjectStore(STORE);
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
}

async function run<T>(
  mode: IDBTransactionMode,
  action: (store: IDBObjectStore) => IDBRequest<T>,
): Promise<T> {
  const database = await open();
  try {
    return await new Promise<T>((resolve, reject) => {
      const request = action(database.transaction(STORE, mode).objectStore(STORE));
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    });
  } finally {
    database.close();
  }
}

/** L'identité rangée dans ce navigateur, ou `null`. */
export async function loadIdentity(): Promise<StoredIdentity | null> {
  return (await run<StoredIdentity | undefined>('readonly', (store) => store.get(KEY))) ?? null;
}

/** Range une identité, à la place de celle qui s'y trouvait. */
export async function storeIdentity(identity: StoredIdentity): Promise<void> {
  await run('readwrite', (store) => store.put(identity, KEY));
}

/** Retire l'identité de ce navigateur. Sans fichier d'export, la clé est perdue. */
export async function clearIdentity(): Promise<void> {
  await run('readwrite', (store) => store.delete(KEY));
}

/** Octets du fichier de clé d'une identité rangée. */
export function keyFileBytes(identity: StoredIdentity): Bytes {
  return utf8(identity.file);
}
