-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- An approved manual refund is done once the office records that it sent the money: after that it leaves the to-transfer
-- list and its bank account is never revealed again.
ALTER TABLE refund_requests ADD COLUMN transferred_at TIMESTAMPTZ, ADD COLUMN transferred_by UUID;
