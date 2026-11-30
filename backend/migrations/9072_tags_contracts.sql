-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- Booking tags of the office (CLEANUS company tags, brain tags) and the contract documents a phone order is agreed
-- under. visible_roles names the console and team roles that see a tag; visible_customer shows it in the customer app.
-- multi: the tag may sit next to others of its kind; representative: the one tag a booking list row shows.
CREATE TABLE tags (
    id               BIGSERIAL PRIMARY KEY,
    name             TEXT NOT NULL UNIQUE CHECK (btrim(name) <> ''),
    color            TEXT NOT NULL DEFAULT '#8E8E93' CHECK (color ~ '^#[0-9A-Fa-f]{6}$'),
    multi            BOOLEAN NOT NULL DEFAULT true,
    representative   BOOLEAN NOT NULL DEFAULT false,
    visible_roles    TEXT[] NOT NULL DEFAULT '{admin,staff}'
                     CHECK (visible_roles <@ ARRAY['admin', 'staff', 'team_leader', 'worker']::TEXT[]),
    visible_customer BOOLEAN NOT NULL DEFAULT false,
    active           BOOLEAN NOT NULL DEFAULT true,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE booking_tags (
    booking_id UUID NOT NULL REFERENCES bookings (id) ON DELETE CASCADE,
    tag_id     BIGINT NOT NULL REFERENCES tags (id),
    tagged_by  UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (booking_id, tag_id)
);
CREATE INDEX booking_tags_tag_idx ON booking_tags (tag_id);

-- The booking keeps what was agreed (bookings.contract_snapshot), so a contract row is switched off, never edited away.
CREATE TABLE contracts (
    id         BIGSERIAL PRIMARY KEY,
    title      TEXT NOT NULL CHECK (btrim(title) <> ''),
    upload_id  UUID REFERENCES uploads (id),
    active     BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
