-- Toss Payments review: the customer sees the final price at checkout and pays at once, with no consultation step
-- deciding the price. Pay-now is the Uzipsa behaviour, so the consult_first switch is stored off on every install,
-- including one with no stored row whose .env still seeds it on (the owner can turn it back on in the console).
-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
INSERT INTO settings (key, value, updated_at) VALUES ('reg.consult_first', 'false'::jsonb, now())
    ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now();
INSERT INTO audit_log (actor_role, action, target, data)
    VALUES ('system', 'settings.update', 'consult_first', '{"value": false, "reason": "pay_now_default"}'::jsonb);
