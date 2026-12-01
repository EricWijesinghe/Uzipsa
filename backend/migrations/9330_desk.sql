-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- M4.3 counselor desk (Electron, Windows). The desk program on a keyphone seat reports its phone's answered/ended
-- signals and heartbeat, reports recording file names (audio stays on that PC), reads its own Centrex password (each
-- delivery logged), and updates itself from a feed the owner signs offline. Routes: DeskRoutes, DeskCallRoutes,
-- DeskUpdateRoutes, all behind feature.call_desk except the public update feed.

-- The desk program's heartbeat (every minute; offline after three) and its first connection.
ALTER TABLE desk_phones
    ADD COLUMN program_connected_at TIMESTAMPTZ,
    ADD COLUMN program_seen_at      TIMESTAMPTZ;

-- The answering keyphone's own report: program_answered_at is when the desk said it picked up (status stays ringing
-- until it ends: that window is "talking"). picked_up: answered on a keyphone the call never rang on (당겨받기).
ALTER TABLE calls
    ADD COLUMN program_answered_at TIMESTAMPTZ,
    ADD COLUMN picked_up           BOOLEAN NOT NULL DEFAULT false;
CREATE INDEX calls_answered_phone_idx ON calls (answered_phone_id, program_answered_at DESC) WHERE program_answered_at IS NOT NULL;
CREATE INDEX calls_ringing_idx ON calls (id) WHERE status = 'ringing';

-- Recording files by name only: the file stays in that seat PC's recording folder; the desk finds it by name.
CREATE TABLE call_recordings (
    id          BIGSERIAL PRIMARY KEY,
    call_id     BIGINT NOT NULL REFERENCES calls (id) ON DELETE CASCADE,
    phone_id    BIGINT REFERENCES desk_phones (id) ON DELETE SET NULL,
    file_name   TEXT NOT NULL CHECK (length(file_name) BETWEEN 1 AND 200 AND file_name !~ '[\\/:*?"<>|]'),
    reported_by UUID REFERENCES staff (id) ON DELETE SET NULL,
    reported_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (call_id, file_name)
);

-- Memo quick tags (counselor V8): short phrases a click or Alt+1..6 puts into the memo, in the admin's order.
CREATE TABLE call_quick_tags (
    id   BIGSERIAL PRIMARY KEY,
    name TEXT NOT NULL UNIQUE CHECK (length(btrim(name)) BETWEEN 1 AND 20),
    sort INT NOT NULL DEFAULT 0
);
INSERT INTO call_quick_tags (name, sort) VALUES
    ('견적만 문의', 1), ('예약 확정', 2), ('날짜 조율 필요', 3), ('할인 요청', 4), ('문자로 견적서 요청', 5), ('다시 연락주기로 함', 6);

-- Every hand-out of a keyphone's Centrex password to its desk (plan §2.3: own desk only, logged per delivery). The
-- password itself is never stored here; ip and user_agent say which PC asked.
CREATE TABLE desk_password_deliveries (
    id           BIGSERIAL PRIMARY KEY,
    phone_id     BIGINT REFERENCES desk_phones (id) ON DELETE SET NULL,
    phone_number TEXT NOT NULL,
    staff_id     UUID REFERENCES staff (id) ON DELETE SET NULL,
    ip           TEXT NOT NULL,
    user_agent   TEXT NOT NULL DEFAULT '' CHECK (length(user_agent) <= 300),
    delivered_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX desk_password_deliveries_phone_idx ON desk_password_deliveries (phone_id, delivered_at DESC);

-- The desk's signed update feed. The developer publishes what the owner signed offline (Ed25519 over version and the
-- installer's SHA-512); the desk checks that signature against the public key built into it before it installs
-- anything, so this row alone cannot push code to the seat PCs. The newest row not withdrawn is the feed.
CREATE TABLE desk_releases (
    id           BIGSERIAL PRIMARY KEY,
    version      TEXT NOT NULL CHECK (version ~ '^[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,6}$'),
    url          TEXT NOT NULL CHECK (url ~ '^https://[^\s]+$' AND length(url) <= 500),
    sha512       TEXT NOT NULL CHECK (sha512 ~ '^[A-Za-z0-9+/]{86}==$'),
    size         BIGINT NOT NULL CHECK (size > 0),
    signature    TEXT NOT NULL CHECK (signature ~ '^[A-Za-z0-9+/]{86}==$'),
    published_by UUID REFERENCES staff (id) ON DELETE SET NULL,
    published_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    withdrawn_at TIMESTAMPTZ
);
