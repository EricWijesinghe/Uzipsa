-- Every change of an office or team booking as one row: status, stage, team progress, assignment, money, message.
-- The id is the team app's sync cursor (it asks for rows after the last id it saw), and client_op_id makes an offline
-- retry from the team app land once. Imported CLEANUS status histories land here too (actor_role 'import').
CREATE TABLE booking_events (
    id           BIGSERIAL PRIMARY KEY,
    booking_id   UUID NOT NULL REFERENCES bookings (id) ON DELETE CASCADE,
    kind         TEXT NOT NULL CHECK (kind IN ('status', 'stage', 'progress', 'assign', 'money', 'message')),
    from_value   TEXT,
    to_value     TEXT,
    actor_role   TEXT NOT NULL CHECK (actor_role IN ('system', 'staff', 'customer', 'pro', 'member', 'import')),
    actor_id     UUID,
    client_op_id TEXT UNIQUE CHECK (length(client_op_id) BETWEEN 1 AND 100),
    at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    data         JSONB NOT NULL DEFAULT '{}'::jsonb
);
CREATE INDEX booking_events_booking_idx ON booking_events (booking_id, id);
