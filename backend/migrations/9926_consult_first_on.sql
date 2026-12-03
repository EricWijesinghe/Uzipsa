-- DODA, going live after the Toss Payments review: every booking starts with a consultation again. 9500 stored the
-- consult_first switch off; that stored "off" is removed, so the switch falls back to its default (on) as it did before
-- the review. A switch stored on (or turned on again in the console) stays as it is.
-- No audit_log row: migrations never write one, so a fresh database starts with an empty audit trail.
-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
DELETE FROM settings WHERE key = 'reg.consult_first' AND value = 'false'::jsonb;
