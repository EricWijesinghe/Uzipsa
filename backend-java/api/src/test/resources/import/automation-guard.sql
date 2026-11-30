-- The columns and table of migrations 9030/9031 (branch eco/m0-5) for tests run before that branch is merged; once
-- it is, these statements change nothing.
ALTER TABLE bookings ADD COLUMN IF NOT EXISTS channel TEXT NOT NULL DEFAULT 'app';
ALTER TABLE bookings ADD COLUMN IF NOT EXISTS source_system TEXT;
ALTER TABLE bookings ADD COLUMN IF NOT EXISTS payment_mode TEXT NOT NULL DEFAULT 'toss';
CREATE TABLE IF NOT EXISTS message_archive (
    id BIGSERIAL PRIMARY KEY, source TEXT NOT NULL, booking_id UUID REFERENCES bookings (id) ON DELETE CASCADE, phone_masked TEXT,
    body TEXT NOT NULL, sent_at TIMESTAMPTZ NOT NULL, account_snapshot JSONB, imported_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
