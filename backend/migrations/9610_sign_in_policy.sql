-- M10.2 sign-in choices: the PIN or fingerprint unlock of the team and console phone apps (the unlock stays on the
-- phone; the server records its kind and ends the phone's session when it is forgotten or revoked), and the factor a
-- staff member wants asked first. Additive: a server from before ignores these columns and the new table.
-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
ALTER TABLE device_bindings
    ADD COLUMN unlock_kind TEXT NOT NULL DEFAULT 'none' CHECK (unlock_kind IN ('none', 'pin', 'biometric'));
ALTER TABLE staff
    ADD COLUMN sign_in_preferred TEXT CHECK (sign_in_preferred IN ('passkey', 'totp'));
-- One row per console phone: the refresh-token family it signed in with (rotation keeps the family).
CREATE TABLE staff_devices (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    staff_id     UUID NOT NULL REFERENCES staff(id) ON DELETE CASCADE,
    family_id    UUID NOT NULL UNIQUE,
    platform     TEXT NOT NULL CHECK (platform IN ('ios', 'android')),
    unlock_kind  TEXT NOT NULL CHECK (unlock_kind IN ('none', 'pin', 'biometric')),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX staff_devices_staff_idx ON staff_devices (staff_id);
