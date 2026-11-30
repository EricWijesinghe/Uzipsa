-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- Every change of an office or team booking as one row: status, stage, team progress, assignment, money, message.
-- The id is the team app's sync cursor (it asks for rows after the last id it saw), and client_op_id makes an offline
-- retry from the team app land once. Imported CLEANUS status histories land here too (actor_role 'import').
-- Ids are taken before commit, so event N can commit after N+1. A sync reads only rows whose tx_id is below
-- pg_snapshot_xmin(pg_current_snapshot()): every transaction that could still add a lower id has then ended. tx_id is
-- added with the table, since its volatile default would rewrite a full table later.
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
    data         JSONB NOT NULL DEFAULT '{}'::jsonb,
    tx_id        XID8 NOT NULL DEFAULT pg_current_xact_id()
);
CREATE INDEX booking_events_booking_idx ON booking_events (booking_id, id);
