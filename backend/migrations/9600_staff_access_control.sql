-- M10.1 account control: a temporary password an admin issued (shown once, stored only as the usual hash) must be
-- replaced at the next sign-in within 24 hours. Additive: a server from before ignores these columns, and the
-- temporary password then works as a plain one until it is changed.
-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
ALTER TABLE staff
    ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN temp_password_expires_at TIMESTAMPTZ,
    ADD COLUMN temp_password_issued_by UUID,
    ADD COLUMN password_changed_at TIMESTAMPTZ,
    ADD COLUMN last_login_at TIMESTAMPTZ;
