-- no-transaction
-- M4.2: call log number search (LIKE %digits%, three or more) without a scan of every call. Needs pg_trgm (0040).
-- One CREATE INDEX CONCURRENTLY per file (see 0041). Failed run: DROP INDEX CONCURRENTLY IF EXISTS, restart.
CREATE INDEX CONCURRENTLY IF NOT EXISTS calls_caller_trgm ON calls USING gin (caller gin_trgm_ops);
