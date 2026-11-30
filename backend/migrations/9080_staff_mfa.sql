-- M1.2 staff sign-in factors. A factor is mandatory for the developer and admins only once feature.staff_mfa is
-- switched on (off by default); without one, sign-in is unchanged. New tables on purpose: the old staff.totp_* columns
-- and staff_recovery_codes (0021, cleared by 9000) stay unread, because a database that went back to Dahae 1.6.x and
-- forward again may hold old enrolments there, and reading them would ask staff for codes they no longer have.
CREATE TABLE staff_totp (
    staff_id    UUID PRIMARY KEY REFERENCES staff(id) ON DELETE CASCADE,
    secret      TEXT NOT NULL,                -- encrypted (crypto AAD staff_totp.secret)
    last_step   BIGINT,                       -- last accepted 30 s step: a seen code is not accepted again
    enabled_at  TIMESTAMPTZ,                  -- NULL while the set-up waits for its first code
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- One-time recovery codes, SHA-256 of the normalised code only.
CREATE TABLE staff_mfa_recovery_codes (
    id         BIGSERIAL PRIMARY KEY,
    staff_id   UUID NOT NULL REFERENCES staff(id) ON DELETE CASCADE,
    code_hash  TEXT NOT NULL,
    used_at    TIMESTAMPTZ
);
CREATE INDEX staff_mfa_recovery_codes_staff_idx ON staff_mfa_recovery_codes (staff_id);

-- Web passkeys: one row per credential, bound to the host (relying party) it was made on.
CREATE TABLE staff_passkeys (
    id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    staff_id       UUID NOT NULL REFERENCES staff(id) ON DELETE CASCADE,
    rp_id          TEXT NOT NULL,
    credential_id  TEXT NOT NULL UNIQUE,          -- base64url
    public_key     TEXT NOT NULL,                 -- SubjectPublicKeyInfo, base64url
    algorithm      INTEGER NOT NULL,              -- COSE: -7 ES256, -8 EdDSA, -257 RS256
    sign_count     BIGINT NOT NULL DEFAULT 0,
    transports     TEXT[] NOT NULL DEFAULT '{}',
    name           TEXT NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_used_at   TIMESTAMPTZ
);
CREATE INDEX staff_passkeys_staff_idx ON staff_passkeys (staff_id);

-- Single-use passkey challenges (deleted as they are answered; expired rows pruned when a new one is made).
CREATE TABLE staff_mfa_challenges (
    id          UUID PRIMARY KEY,
    staff_id    UUID NOT NULL REFERENCES staff(id) ON DELETE CASCADE,
    purpose     TEXT NOT NULL CHECK (purpose IN ('register', 'login', 'stepup')),
    challenge   TEXT NOT NULL,
    rp_id       TEXT NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX staff_mfa_challenges_expiry_idx ON staff_mfa_challenges (expires_at);
