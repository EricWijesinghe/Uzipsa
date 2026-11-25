-- Uzipsa takes payments through Toss Payments only. New rows that name no gateway land on Toss; existing rows keep
-- the gateway they started on (a 'portone' row is never charged or looked up again). Every release since 0500 sets
-- the gateway on insert, so a rollback is unaffected (constant defaults: no table rewrite).
ALTER TABLE checkouts ALTER COLUMN gateway SET DEFAULT 'tosspayments';
ALTER TABLE payment_methods ALTER COLUMN gateway SET DEFAULT 'tosspayments';
