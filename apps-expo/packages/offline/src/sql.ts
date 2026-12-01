// The slice of SQLite the offline store uses. On the phone it is expo-sqlite built with SQLCipher (secure-db.ts);
// tests use Node's built-in SQLite. Same SQL either way.

export type SqlValue = string | number | null;

export interface Sql {
  run(sql: string, ...params: SqlValue[]): Promise<void>;
  all<T>(sql: string, ...params: SqlValue[]): Promise<T[]>;
  /** Runs `task` in one transaction: all of it lands or none. */
  tx(task: () => Promise<void>): Promise<void>;
}

/** Tables of the team app's store. `version` in kv lets a later release migrate. */
export const SCHEMA = [
  'CREATE TABLE IF NOT EXISTS kv (key TEXT PRIMARY KEY, value TEXT NOT NULL)',
  // Job views as the server sent them, minus the customer's phone (fetched on demand, never cached).
  'CREATE TABLE IF NOT EXISTS jobs (id TEXT PRIMARY KEY, visit_date TEXT NOT NULL, body TEXT NOT NULL)',
  `CREATE TABLE IF NOT EXISTS outbox (
     seq INTEGER PRIMARY KEY AUTOINCREMENT, op_id TEXT NOT NULL UNIQUE, job_id TEXT NOT NULL, method TEXT NOT NULL,
     path TEXT NOT NULL, body TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, next_at INTEGER NOT NULL DEFAULT 0,
     blocked TEXT, created_at INTEGER NOT NULL)`,
  `CREATE TABLE IF NOT EXISTS photos (
     id TEXT PRIMARY KEY, job_id TEXT NOT NULL, local_uri TEXT NOT NULL, url TEXT, attempts INTEGER NOT NULL DEFAULT 0,
     next_at INTEGER NOT NULL DEFAULT 0, rejected TEXT, created_at INTEGER NOT NULL)`,
];

export async function migrate(sql: Sql): Promise<void> {
  for (const s of SCHEMA) await sql.run(s);
}

/** Wait before retry `attempt` (1-based): 2^attempt s capped at 5 min, plus up to a second of jitter. */
export const retryDelayMs = (attempt: number, random: () => number = Math.random) =>
  Math.min(300_000, 1000 * 2 ** attempt) + Math.floor(random() * 1000);
