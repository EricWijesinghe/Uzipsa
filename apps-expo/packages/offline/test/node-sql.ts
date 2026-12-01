// The store's SQL on Node's built-in SQLite, in memory: the same statements the phone runs (minus the encryption).
import { migrate, type Sql, type SqlValue } from '../src/sql';

/** The part of node:sqlite used here, typed locally so the app's type check never pulls in Node's globals. */
interface NodeDb {
  prepare(sql: string): { run(...params: SqlValue[]): unknown; all(...params: SqlValue[]): unknown[] };
  exec(sql: string): void;
}
// eslint-disable-next-line @typescript-eslint/no-require-imports
const { DatabaseSync } = require('node:sqlite') as { DatabaseSync: new (path: string) => NodeDb };

export async function memorySql(): Promise<Sql> {
  const db = new DatabaseSync(':memory:');
  const sql: Sql = {
    run: async (q, ...params: SqlValue[]) => {
      db.prepare(q).run(...params);
    },
    all: async <T>(q: string, ...params: SqlValue[]) => db.prepare(q).all(...params) as T[],
    tx: async (task) => {
      db.exec('BEGIN');
      try {
        await task();
        db.exec('COMMIT');
      } catch (e) {
        db.exec('ROLLBACK');
        throw e;
      }
    },
  };
  await migrate(sql);
  return sql;
}
