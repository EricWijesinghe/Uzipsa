-- Toss Payments review: the customer sees the final price at checkout and pays at once, with no consultation step
-- deciding the price. Pay-now is the Uzipsa behaviour, so a stored consult_first switch from an earlier install is set
-- off (the owner can still turn it back on in the console).
-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
UPDATE settings SET value = 'false'::jsonb, updated_at = now() WHERE key = 'reg.consult_first';
