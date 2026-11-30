-- Message logs imported from the old company systems, kept for reading only. No send path reads this table, so an
-- imported message can never be sent again (the send queue is notification_outbox).
CREATE TABLE message_archive (
    id               BIGSERIAL PRIMARY KEY,
    source           TEXT NOT NULL CHECK (source IN ('brain', 'cleanus', 'counselor')),
    booking_id       UUID REFERENCES bookings (id) ON DELETE CASCADE,
    phone_masked     TEXT,
    body             TEXT NOT NULL,
    sent_at          TIMESTAMPTZ NOT NULL,
    account_snapshot JSONB,
    imported_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX message_archive_booking_idx ON message_archive (booking_id, sent_at);
