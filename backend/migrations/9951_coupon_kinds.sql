-- x07/x07a: coupon kinds the console makes, and when each is given (moment): at sign-up, after a review, from a banner,
-- or by hand. A given coupon is an ordinary coupons row that names its kind; one per customer per kind. The expiry is a
-- fixed day (expires_on, the end of that KST day) or a number of days from the giving (valid_days, else 14).
-- Additive: a server from before never reads coupon_kinds and leaves kind_id NULL.
CREATE TABLE coupon_kinds (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name         TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 60),
    amount       BIGINT NOT NULL CHECK (amount > 0 AND amount <= 10000000),
    service_code TEXT REFERENCES services (code),
    moment       TEXT NOT NULL CHECK (moment IN ('signup', 'review', 'banner', 'manual')),
    expires_on   DATE,
    valid_days   INT CHECK (valid_days BETWEEN 1 AND 3650),
    active       BOOLEAN NOT NULL DEFAULT TRUE,
    created_by   UUID NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE coupons ADD COLUMN kind_id UUID REFERENCES coupon_kinds (id);
CREATE UNIQUE INDEX coupons_one_per_kind ON coupons (user_id, kind_id) WHERE kind_id IS NOT NULL;
