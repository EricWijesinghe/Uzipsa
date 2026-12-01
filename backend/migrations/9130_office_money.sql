-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- Office money (M2.4). A deposit link is the 예약금 Toss payment link texted to a phone-order customer: only its SHA-256
-- is stored, one live link per booking, and it pays exactly the amount it was sent for. Paying it runs the normal
-- checkout (toss-confirm), so nothing else about money changes here.
CREATE TABLE deposit_links (
    token_hash  TEXT PRIMARY KEY,
    booking_id  UUID NOT NULL UNIQUE REFERENCES bookings(id) ON DELETE CASCADE,
    amount      BIGINT NOT NULL CHECK (amount > 0),
    created_by  UUID NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ NOT NULL
);
-- The staff member who typed a payee account for a leader or worker (NULL when the payee changed it): that person can
-- never approve the same change (maker-checker).
ALTER TABLE payout_accounts ADD COLUMN changed_by UUID;
