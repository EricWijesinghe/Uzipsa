-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- A customer the office booked by phone (M2.1) who has never signed in to the app. The first sign-in with that phone
-- opens the account as a new sign-up (consents, name) and clears the flag. A constant default rewrites nothing.
ALTER TABLE users ADD COLUMN guest BOOLEAN NOT NULL DEFAULT false;
