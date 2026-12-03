-- Audit 3.7: each booking an import batch inserted or updated, as it stood right after the commit (the whole row less
-- updated_at and version). The revert compares it with the booking now and refuses when the office has changed it since,
-- instead of deleting the booking or putting the old values back over the edit. Older batches keep NULL (nothing to compare).
ALTER TABLE import_log ADD COLUMN IF NOT EXISTS after JSONB;
