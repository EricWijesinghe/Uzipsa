-- no-transaction
-- The customer intake link finds its booking by the token's hash, and one token opens one booking.
CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS bookings_intake_token_idx ON bookings (intake_token_hash) WHERE intake_token_hash IS NOT NULL;
