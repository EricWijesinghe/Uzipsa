-- no-transaction
-- One pool row per install: every DODA worker belongs to it.
-- Failed run: DROP INDEX CONCURRENTLY IF EXISTS pros_one_pool; restart (an INVALID index would be skipped by IF NOT EXISTS).
CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS pros_one_pool ON pros (kind) WHERE kind = 'pool';
