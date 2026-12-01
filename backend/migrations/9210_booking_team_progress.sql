-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- The team leader's field progress on a job (M3.2): arrived, started, done, in that order only. It sits beside status
-- (the -1..3 contract) and stage (the office steps), so a step never overwrites the office pipeline. Every step is also
-- a booking_events row (kind progress) written in the same transaction; that row's id is the team app's sync cursor.
-- Progress is not an edit: it does not bump version, so a leader's queued offline steps never conflict with each other.
ALTER TABLE bookings ADD COLUMN progress TEXT;
ALTER TABLE bookings ADD CONSTRAINT bookings_progress_check CHECK (progress IN ('arrived', 'started', 'done')) NOT VALID;
ALTER TABLE bookings VALIDATE CONSTRAINT bookings_progress_check;
