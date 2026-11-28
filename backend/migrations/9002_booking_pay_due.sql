-- Consult-first flow: a payment request (the price staff send in the chat) is payable until pay_due_at. After that
-- the booking is cancelled and its seat is free again. Nullable and unread by older releases, so a rollback is
-- unaffected. Requests already priced before this release get a full default window (48 hours) from the upgrade.
ALTER TABLE bookings ADD COLUMN pay_due_at TIMESTAMPTZ;
UPDATE bookings SET pay_due_at = now() + interval '48 hours' WHERE status = 0 AND final_price IS NOT NULL;
