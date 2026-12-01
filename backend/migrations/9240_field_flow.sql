-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- The team leader's field flow (M3.4). Every column is nullable or defaulted and the tables are new, so the app booking
-- path and the partner flow are unchanged.
--
-- job_photos: before and after photos the leader takes on the job, added one by one as they upload (the offline queue
-- sends them late), so a job shows how many of each it has long before it is marked done. file is the /files/<name>
-- path of an upload the leader made; the completion report copies the lists when the job is done.
CREATE TABLE job_photos (
    id         BIGSERIAL PRIMARY KEY,
    booking_id UUID NOT NULL REFERENCES bookings (id) ON DELETE CASCADE,
    side       TEXT NOT NULL CHECK (side IN ('before', 'after')),
    file       TEXT NOT NULL CHECK (file ~ '^/files/[0-9a-fA-F]{32}\.[a-z]+$'),
    taken_by   UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (booking_id, file)
);
CREATE INDEX job_photos_booking_idx ON job_photos (booking_id, side, id);

-- 검수 사인: the customer signs on the leader's phone at the end of the job. One per booking (a new signature replaces
-- the old until the day is settled); notice is the text the customer agreed to, kept as shown.
CREATE TABLE inspection_signs (
    booking_id  UUID PRIMARY KEY REFERENCES bookings (id) ON DELETE CASCADE,
    file        TEXT NOT NULL CHECK (file ~ '^/files/[0-9a-fA-F]{32}\.[a-z]+$'),
    notice      TEXT NOT NULL CHECK (char_length(notice) BETWEEN 1 AND 500),
    signer_name TEXT CHECK (char_length(signer_name) <= 40),
    signed_by   UUID NOT NULL,
    signed_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 추가금 reason, as the leader typed it (the amount is extra_amount, 9073).
ALTER TABLE bookings ADD COLUMN extra_note TEXT;
ALTER TABLE bookings ADD CONSTRAINT bookings_extra_note_check CHECK (char_length(extra_note) <= 200) NOT VALID;

-- The leader's daily settle writes onto the job's settlement: collected_amount is the cash the leader kept (only on a
-- leader_collected row), settled_at when the leader settled it, settle_approved_* the admin who confirmed the day.
-- An approved row is locked for the leader; the admin's undo clears the approval.
ALTER TABLE settlements
    ADD COLUMN collected_amount   BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN settled_at         TIMESTAMPTZ,
    ADD COLUMN settle_approved_by UUID,
    ADD COLUMN settle_approved_at TIMESTAMPTZ;
ALTER TABLE settlements ADD CONSTRAINT settlements_collected_check
    CHECK (collected_amount >= 0 AND (collected_amount = 0 OR settle_kind = 'leader_collected')) NOT VALID;
