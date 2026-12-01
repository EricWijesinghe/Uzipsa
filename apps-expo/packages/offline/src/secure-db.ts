// The encrypted store on the phone: expo-sqlite built with SQLCipher (the team app's config plugin sets
// useSQLCipher), keyed by 32 random bytes kept in the Keychain / Keystore. It refuses to open without SQLCipher, so
// job data never lands in a plain file.
import { getRandomBytes } from 'expo-crypto';
import * as SecureStore from 'expo-secure-store';
import { deleteDatabaseAsync, openDatabaseAsync, type SQLiteDatabase } from 'expo-sqlite';

import { migrate, type Sql, type SqlValue } from './sql';

const KEY_NAME = 'uzipsa.offline.key';
const DB_NAME = 'team-offline.db';

const hex = (bytes: Uint8Array) => Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');

async function storeKey(): Promise<string> {
  const kept = await SecureStore.getItemAsync(KEY_NAME);
  if (kept && /^[0-9a-f]{64}$/.test(kept)) return kept;
  const key = hex(getRandomBytes(32));
  await SecureStore.setItemAsync(KEY_NAME, key, { keychainAccessible: SecureStore.WHEN_UNLOCKED_THIS_DEVICE_ONLY });
  return key;
}

function wrap(db: SQLiteDatabase): Sql {
  return {
    run: async (sql, ...params: SqlValue[]) => {
      await db.runAsync(sql, ...params);
    },
    all: (sql, ...params: SqlValue[]) => db.getAllAsync(sql, ...params),
    // Same connection (an exclusive transaction would need its own handle); store writes are short and awaited in turn.
    tx: (task) => db.withTransactionAsync(task),
  };
}

async function unlock(key: string): Promise<SQLiteDatabase> {
  const db = await openDatabaseAsync(DB_NAME);
  try {
    const cipher = await db.getAllAsync<{ cipher_version?: string }>('PRAGMA cipher_version');
    if (!cipher[0]?.cipher_version) throw new Error('sqlcipher_missing');
    await db.execAsync(`PRAGMA key = "x'${key}'"`);
    // A wrong key fails here, not on the first real read.
    await db.getAllAsync('SELECT count(*) FROM sqlite_master');
    return db;
  } catch (e) {
    // Closed before the caller deletes the file (an open database cannot be deleted); the first error is the one thrown.
    await db.closeAsync().catch(() => undefined);
    throw e;
  }
}

/**
 * Opens (and migrates) the encrypted store. A store the key cannot open (key lost with a reinstall or a restore) is
 * unreadable anyway: it is deleted and started fresh; the server keeps the truth and the next sync refills it.
 */
export async function openSecureDb(): Promise<Sql> {
  const key = await storeKey();
  let db: SQLiteDatabase;
  try {
    db = await unlock(key);
  } catch (e) {
    if (e instanceof Error && e.message === 'sqlcipher_missing') throw e;
    await deleteDatabaseAsync(DB_NAME);
    db = await unlock(key);
  }
  const sql = wrap(db);
  await migrate(sql);
  return sql;
}
