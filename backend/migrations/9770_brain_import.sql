-- M7.4 brain import: the worker wallets' closing statement and the index of the Google Drive job photos.
--
-- import_wallet_statements: one row per brain wallet, written by the import and read-only after. It records what each
-- worker's wallet held at the dump (balance, the ledger's own total, open and rejected withdrawal requests) so the
-- office settles every balance by hand in the old system before cutover. Nothing here is ever paid out: no payout,
-- settlement or opening balance is made from it (PLAN-final §9 money rules).
CREATE TABLE import_wallet_statements (
    brain_user_id    TEXT PRIMARY KEY CHECK (btrim(brain_user_id) <> ''),
    worker_name      TEXT,
    role             TEXT,
    balance          BIGINT NOT NULL,
    prev_balance     BIGINT NOT NULL,
    ledger_balance   BIGINT,
    ledger_rows      INT NOT NULL CHECK (ledger_rows >= 0),
    pending_requests INT NOT NULL CHECK (pending_requests >= 0),
    pending_amount   BIGINT NOT NULL CHECK (pending_amount >= 0),
    rejected_amount  BIGINT NOT NULL CHECK (rejected_amount >= 0),
    mismatch         BOOLEAN NOT NULL,
    closed           BOOLEAN NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- import_photo_index: the BEFORE/AFTER photos brain kept in DODA's Google Drive (/BRAIN_SYS/<yyyyMMdd_address>/before|after),
-- one row per file, linked to the imported booking. The files stay in Drive; the row keeps the Drive file id until
-- keep_until (visit date + the photo retention period, 3 years by default), after which the retention job drops it.
CREATE TABLE import_photo_index (
    id            BIGSERIAL PRIMARY KEY,
    booking_id    UUID NOT NULL REFERENCES bookings (id) ON DELETE CASCADE,
    kind          TEXT NOT NULL CHECK (kind IN ('before', 'after')),
    drive_file_id TEXT NOT NULL CHECK (drive_file_id ~ '^[A-Za-z0-9_-]{1,200}$'),
    file_name     TEXT NOT NULL,
    mime_type     TEXT,
    taken_at      TIMESTAMPTZ,
    keep_until    DATE NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX import_photo_index_file ON import_photo_index (drive_file_id);
CREATE INDEX import_photo_index_booking ON import_photo_index (booking_id);
CREATE INDEX import_photo_index_keep ON import_photo_index (keep_until);
