-- Where a booking came from, which old company system still owns it, and how it is paid. The jobs and customer notices
-- run only for bookings Automation.allowed passes: never an imported one, and one an old system still owns only after
-- that system's cutover switch (settings key feature.cutover.<system>) is on. Every existing row gets the defaults, so
-- the checks are added NOT VALID: they hold for every new write without scanning the table under its lock.
ALTER TABLE bookings ADD COLUMN channel TEXT NOT NULL DEFAULT 'app';
ALTER TABLE bookings ADD COLUMN source_system TEXT;
ALTER TABLE bookings ADD COLUMN payment_mode TEXT NOT NULL DEFAULT 'toss';
ALTER TABLE bookings ADD CONSTRAINT bookings_channel_check CHECK (channel IN ('app', 'phone', 'import')) NOT VALID;
ALTER TABLE bookings ADD CONSTRAINT bookings_source_system_check CHECK (source_system IN ('brain', 'cleanus', 'counselor')) NOT VALID;
ALTER TABLE bookings ADD CONSTRAINT bookings_payment_mode_check CHECK (payment_mode IN ('toss', 'offline')) NOT VALID;
