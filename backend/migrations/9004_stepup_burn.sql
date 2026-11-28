-- Step-up tokens for owner-only routes are single-use: each id (jti) is recorded here when it is spent.
-- Rows are pruned once the token could no longer be used (see routes::staff_stepup::require_owner_stepup).
CREATE TABLE stepup_burned (
    jti         UUID PRIMARY KEY,
    expires_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX stepup_burned_expiry_idx ON stepup_burned (expires_at);
