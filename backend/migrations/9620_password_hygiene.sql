-- M10.3 breach alerts: the last five staff passwords (Argon2id hashes, as staff.password_hash; never plaintext) so a
-- new one cannot repeat them, and the time a sign-in found the current password in a known breach. Additive: a server
-- from before ignores both.
SET LOCAL lock_timeout = '5s';
CREATE TABLE staff_password_history (
    id         BIGSERIAL PRIMARY KEY,
    staff_id   UUID NOT NULL REFERENCES staff (id) ON DELETE CASCADE,
    hash       TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX staff_password_history_staff ON staff_password_history (staff_id, id DESC);
ALTER TABLE staff ADD COLUMN password_breached_at TIMESTAMPTZ;
