-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- The customer intake page (M2.2, feature.intake_link) writes what has a column of its own into it (address, area, house
-- state, time slot, depositor, door code, contract snapshot). The rest of a submission lands here: the preferred visit
-- date, the juso district when it differs from the booking's, the PIPA notice version shown. No free text (the notes go
-- to visit_notes, which privacy erasure already covers). Nullable without a default, so adding it rewrites nothing.
ALTER TABLE bookings ADD COLUMN intake_answers JSONB;
