-- Refunds that wait for an admin. Once feature.developer_guard is on, a staff (consultant) cancel refunds nothing itself:
-- it leaves one pending row here, and an admin approves it with a password step-up (routes RefundRequestRoutes).
-- amount NULL means everything still paid. bank_enc/holder/approved_by_2 are for the manual two-person refund (M2.4).
-- Staff ids carry no foreign key, like audit_log: staff rows are never deleted, and test resets empty staff freely.
CREATE TABLE refund_requests (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    booking_id    UUID NOT NULL REFERENCES bookings(id) ON DELETE CASCADE,
    amount        BIGINT CHECK (amount IS NULL OR amount >= 0),
    bank_enc      TEXT,
    holder        TEXT,
    requested_by  UUID NOT NULL,
    approved_by   UUID,
    approved_by_2 UUID,
    state         TEXT NOT NULL DEFAULT 'pending' CHECK (state IN ('pending', 'approved', 'rejected')),
    refunded      BIGINT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    decided_at    TIMESTAMPTZ
);
CREATE UNIQUE INDEX refund_requests_one_pending ON refund_requests (booking_id) WHERE state = 'pending';
CREATE INDEX refund_requests_state_idx ON refund_requests (state, created_at DESC);
