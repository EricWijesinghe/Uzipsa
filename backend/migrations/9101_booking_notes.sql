-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- Office notes on a booking (M2.1): staff only, never shown to the customer or the team app. Append-only, so a note
-- keeps who wrote it and when; a correction is a new note. staff_id carries no foreign key, like audit_log and
-- refund_requests: staff rows are never deleted, and test resets empty staff freely.
CREATE TABLE booking_notes (
    id         BIGSERIAL PRIMARY KEY,
    booking_id UUID NOT NULL REFERENCES bookings (id) ON DELETE CASCADE,
    staff_id   UUID NOT NULL,
    body       TEXT NOT NULL CHECK (btrim(body) <> '' AND length(body) <= 2000),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX booking_notes_booking_idx ON booking_notes (booking_id, id);
