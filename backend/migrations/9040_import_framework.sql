-- Import of the old company systems (brain, CLEANUS, counselor). A batch stages one source dump, gets a dry-run
-- report whose hash the developer approves, and commits in one transaction. import_rows is the current map from a
-- source row to the Uzipsa row (checksum for the next re-diff, tombstone when the source row is gone); import_log is
-- what each committed batch changed, so a batch can be reverted by its id. A commit deletes the staged rows it mapped;
-- pending-target rows stay staged for Phase 1-3.
CREATE TABLE import_batches (
    id            UUID PRIMARY KEY,
    source        TEXT NOT NULL CHECK (source IN ('brain', 'cleanus', 'counselor')),
    job_id        UUID,
    dump_sha256   TEXT NOT NULL CHECK (dump_sha256 ~ '^[0-9a-f]{64}$'),
    state         TEXT NOT NULL DEFAULT 'staged'
                  CHECK (state IN ('staged', 'reported', 'approved', 'committed', 'reverted', 'superseded')),
    source_tables JSONB NOT NULL DEFAULT '{}'::jsonb,
    options       JSONB NOT NULL DEFAULT '{}'::jsonb,
    report        JSONB,
    report_hash   TEXT,
    created_by    UUID NOT NULL,
    approved_by   UUID,
    approved_at   TIMESTAMPTZ,
    committed_at  TIMESTAMPTZ,
    reverted_at   TIMESTAMPTZ,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX import_batches_committed_idx ON import_batches (committed_at) WHERE state = 'committed';

CREATE TABLE import_rows (
    source        TEXT NOT NULL CHECK (source IN ('brain', 'cleanus', 'counselor')),
    entity        TEXT NOT NULL,
    src_key       TEXT NOT NULL,
    dst_table     TEXT NOT NULL,
    dst_id        TEXT NOT NULL,
    checksum      TEXT NOT NULL,
    batch_id      UUID NOT NULL REFERENCES import_batches (id),
    tombstoned_at TIMESTAMPTZ,
    PRIMARY KEY (source, entity, src_key)
);
-- Customer booking routes hide imported bookings by this lookup.
CREATE INDEX import_rows_dst_idx ON import_rows (dst_table, dst_id);

CREATE TABLE import_log (
    id        BIGSERIAL PRIMARY KEY,
    batch_id  UUID NOT NULL REFERENCES import_batches (id),
    kind      TEXT NOT NULL CHECK (kind IN ('map', 'dst_insert', 'dst_update')),
    entity    TEXT,
    src_key   TEXT,
    dst_table TEXT,
    dst_id    TEXT,
    before    JSONB
);
CREATE INDEX import_log_batch_idx ON import_log (batch_id, id);

-- Old order numbers and links (brain order_number, CLEANUS order_no and uuid) that find the imported booking.
CREATE TABLE booking_aliases (
    alias      TEXT PRIMARY KEY,
    source     TEXT NOT NULL CHECK (source IN ('brain', 'cleanus')),
    booking_id UUID NOT NULL REFERENCES bookings (id) ON DELETE CASCADE
);
CREATE INDEX booking_aliases_booking_idx ON booking_aliases (booking_id);

-- Staged source rows, one table per source: only the listed columns (never credentials, bank accounts or file contents;
-- CLEANUS: DODA's company only), as JSON.
CREATE TABLE import_stage_brain_rows (
    batch_id  UUID NOT NULL REFERENCES import_batches (id) ON DELETE CASCADE,
    src_table TEXT NOT NULL,
    src_key   TEXT NOT NULL,
    data      JSONB NOT NULL,
    checksum  TEXT NOT NULL,
    PRIMARY KEY (batch_id, src_table, src_key)
);
CREATE TABLE import_stage_cleanus_rows (LIKE import_stage_brain_rows INCLUDING ALL);
ALTER TABLE import_stage_cleanus_rows ADD FOREIGN KEY (batch_id) REFERENCES import_batches (id) ON DELETE CASCADE;
CREATE TABLE import_stage_counselor_rows (LIKE import_stage_brain_rows INCLUDING ALL);
ALTER TABLE import_stage_counselor_rows ADD FOREIGN KEY (batch_id) REFERENCES import_batches (id) ON DELETE CASCADE;
