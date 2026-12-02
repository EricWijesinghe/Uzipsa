-- M10.5 access governance: why an account was switched off (`stale` = the daily stale-accounts job, after the number
-- of days the owner set; NULL = by hand). Cleared when an admin switches the account back on. Additive: a server from
-- before ignores both columns.
-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
ALTER TABLE staff ADD COLUMN disabled_reason TEXT CHECK (length(disabled_reason) <= 40);
ALTER TABLE team_members ADD COLUMN disabled_reason TEXT CHECK (length(disabled_reason) <= 40);
