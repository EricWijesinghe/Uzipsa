-- no-transaction
-- M3.5: one crew thread per pool worker (the find-or-create in TeamCommsRoutes conflicts on it).
-- One CREATE INDEX CONCURRENTLY per file (see 0041). Failed run: DROP INDEX CONCURRENTLY IF EXISTS, restart.
CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS chat_threads_crew_member_uidx ON chat_threads (member_id) WHERE audience = 'crew' AND member_id IS NOT NULL;
