-- Marks every booking that exists before this release (the default is true for the rows already there, and new rows
-- get false). The V1 rules cancel a visit-started request and close an unpriced one; pre-V1 rows keep to their own
-- deadline for those. A pre-V1 priced request whose visit has already started loses its 48 hour deadline here, so
-- no rule cancels it and it stays as staff left it.
ALTER TABLE bookings ADD COLUMN pre_v1 BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE bookings ALTER COLUMN pre_v1 SET DEFAULT FALSE;
UPDATE bookings SET pay_due_at = NULL
 WHERE status = 0 AND pay_due_at IS NOT NULL
   AND ((visit_date + make_interval(hours => start_hour::int)) AT TIME ZONE 'Asia/Seoul') <= now();
