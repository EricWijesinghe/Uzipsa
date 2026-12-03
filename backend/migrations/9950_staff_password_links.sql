-- k01a: a staff member who forgot the password asks for a reset link (switch feature.password_link). The server has no
-- mail sending, so the link goes by SMS to the account's own phone. A link works once, for 30 minutes; only a keyed
-- hash of its token is stored. Additive: a server from before never reads this table.
CREATE TABLE staff_password_links (
    id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    staff_id   UUID NOT NULL REFERENCES staff (id) ON DELETE CASCADE,
    token_hash TEXT NOT NULL UNIQUE,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at    TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX staff_password_links_staff_idx ON staff_password_links (staff_id, created_at DESC);
