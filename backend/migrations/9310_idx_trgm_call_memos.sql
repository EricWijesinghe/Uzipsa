-- no-transaction
-- M4.2: call log memo search (ILIKE %words%) without a scan of every memo. Needs pg_trgm (0040).
-- One CREATE INDEX CONCURRENTLY per file (see 0041). Failed run: DROP INDEX CONCURRENTLY IF EXISTS, restart.
CREATE INDEX CONCURRENTLY IF NOT EXISTS call_memos_body_trgm ON call_memos USING gin (body gin_trgm_ops);
