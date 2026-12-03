-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- CLEANUS import, people and files (M7.3). Both tables are new, so nothing that runs today reads or writes them.
--
-- pro_aliases: the old-system ids a team leader is known by (the CLEANUS member uuid), as booking_aliases does for
-- bookings. Leaders sign in by phone code on the team app; no password ever comes across.
CREATE TABLE pro_aliases (
    alias      TEXT PRIMARY KEY CHECK (btrim(alias) <> ''),
    source     TEXT NOT NULL CHECK (source IN ('cleanus')),
    pro_id     UUID NOT NULL REFERENCES pros (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX pro_aliases_pro_idx ON pro_aliases (pro_id);

-- import_files: files an import found but has not copied yet (CLEANUS inspection signs and contract documents live on
-- R2). storage_key is the object key in the old bucket; the copy fills copied_to with the /files/ name once DODA gives
-- read access. meta keeps what the sign was taken under (notice, signed_at, signed_by) for the inspection_signs row
-- the copy writes then.
CREATE TABLE import_files (
    id           BIGSERIAL PRIMARY KEY,
    source       TEXT NOT NULL CHECK (source IN ('cleanus')),
    kind         TEXT NOT NULL CHECK (kind IN ('inspection_sign', 'contract_doc')),
    storage_key  TEXT NOT NULL CHECK (char_length(storage_key) BETWEEN 1 AND 500),
    content_type TEXT CHECK (char_length(content_type) <= 100),
    bytes        BIGINT CHECK (bytes >= 0),
    booking_id   UUID REFERENCES bookings (id) ON DELETE CASCADE,
    contract_id  BIGINT REFERENCES contracts (id) ON DELETE CASCADE,
    meta         JSONB NOT NULL DEFAULT '{}'::jsonb,
    copied_to    TEXT CHECK (copied_to ~ '^/files/[0-9a-fA-F]{32}\.[a-z]+$'),
    copied_at    TIMESTAMPTZ,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK ((kind = 'inspection_sign' AND booking_id IS NOT NULL AND contract_id IS NULL)
        OR (kind = 'contract_doc' AND contract_id IS NOT NULL AND booking_id IS NULL))
);
CREATE UNIQUE INDEX import_files_one_sign ON import_files (booking_id) WHERE kind = 'inspection_sign';
CREATE UNIQUE INDEX import_files_one_contract_doc ON import_files (contract_id) WHERE kind = 'contract_doc';
CREATE INDEX import_files_waiting_idx ON import_files (source, kind) WHERE copied_at IS NULL;
