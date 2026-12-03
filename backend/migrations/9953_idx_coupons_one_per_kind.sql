-- no-transaction
-- x07/x07a: one coupon per customer per kind (CouponKindRoutes gives with ON CONFLICT on it).
-- One CREATE INDEX CONCURRENTLY per file (see 0041). Failed run: DROP INDEX CONCURRENTLY IF EXISTS, restart.
CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS coupons_one_per_kind ON coupons (user_id, kind_id) WHERE kind_id IS NOT NULL;
