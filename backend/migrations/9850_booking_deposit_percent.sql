-- Deposit structure option (owner setting deposit_mode in 운영 규칙): with deposit_mode = percent a payment request asks
-- for deposit_percent of the price now and the rest (잔금) after the work. deposit_percent records the share the request
-- was sent with, so a coupon put on later comes off the 잔금 first even after the owner changed the setting. NULL: the
-- request asks for the whole price (deposit_mode = full, today's behaviour) or was sent before this column.
-- Additive: a server from before never reads it.
ALTER TABLE bookings ADD COLUMN deposit_percent SMALLINT CHECK (deposit_percent BETWEEN 1 AND 100);
