-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- M3.1 team app sign-in (TeamAuthRoutes, behind feature.team_app). A team leader (pros kind crew) or a pool worker
-- (team_members) signs in on one phone at a time: the first sign-in binds that device; a sign-in on another device waits
-- (pending) until the office or the bound device approves it, which revokes the old binding. claim_hash is the SHA-256
-- of the one-time token the waiting device collects its tokens with. A pending row older than a day is dead.
-- key_hash is the SHA-256 of the device key the server hands the phone when it binds (first sign-in or claim); the
-- phone proves it is the bound one with that key, never with device_id, which is only a label.
CREATE TABLE device_bindings (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    actor_kind   TEXT NOT NULL CHECK (actor_kind IN ('pro', 'member')),
    actor_id     UUID NOT NULL,
    device_id    TEXT NOT NULL CHECK (length(device_id) BETWEEN 16 AND 64),
    label        TEXT NOT NULL DEFAULT '' CHECK (length(label) <= 80),
    status       TEXT NOT NULL CHECK (status IN ('pending', 'active', 'revoked')),
    claim_hash   TEXT,
    key_hash     TEXT,
    approved_by  UUID,
    approved_via TEXT CHECK (approved_via IN ('first', 'office', 'device')),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    approved_at  TIMESTAMPTZ,
    revoked_at   TIMESTAMPTZ
);
CREATE UNIQUE INDEX device_bindings_one_active ON device_bindings (actor_kind, actor_id) WHERE status = 'active';
CREATE INDEX device_bindings_actor_idx ON device_bindings (actor_id);
CREATE UNIQUE INDEX device_bindings_claim_idx ON device_bindings (claim_hash) WHERE claim_hash IS NOT NULL;
-- Team app refresh tokens carry their device: revoking the binding ends that device's session at its next refresh.
ALTER TABLE refresh_tokens ADD COLUMN device_id TEXT;
-- Store-review demo scope: a demo crew sees only demo bookings, and a real crew never sees one.
ALTER TABLE pros ADD COLUMN demo BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE bookings ADD COLUMN demo BOOLEAN NOT NULL DEFAULT false;
