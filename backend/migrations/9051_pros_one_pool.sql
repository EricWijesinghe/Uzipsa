-- no-transaction
-- One pool row per install: every DODA worker belongs to it.
CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS pros_one_pool ON pros (kind) WHERE kind = 'pool';
