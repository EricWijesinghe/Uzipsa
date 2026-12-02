-- M4.1 call desk (counselor V1-V16 shapes on Postgres; routes CallWebhookRoutes, CallDeskRoutes, behind feature.call_desk).
-- Customers ring a 050 number (Delphicom); the call rings LG U+ Centrex 070 keyphones on the office desks. Delphicom
-- start/end CDRs and Centrex ring callbacks arrive in any order and are merged into one calls row per call under
-- pg_advisory_xact_lock(hashtext(caller)), so two API nodes never split a call.

-- The office keyphones (070). The Centrex web password is AES-GCM (Crypto.Aad.DESK_PHONE_PASSWORD), written by the
-- developer only and never returned. The ring callback carries a per-phone token over plain HTTP (Centrex has no
-- HTTPS callbacks); only its SHA-256 is kept, so a database read cannot forge rings.
CREATE TABLE desk_phones (
    id                  BIGSERIAL PRIMARY KEY,
    number              TEXT NOT NULL UNIQUE CHECK (number ~ '^[0-9]{8,12}$'),
    exten               TEXT CHECK (exten ~ '^[0-9]{1,8}$'),
    label               TEXT NOT NULL DEFAULT '' CHECK (length(label) <= 40),
    staff_id            UUID REFERENCES staff (id) ON DELETE SET NULL,
    centrex_pass_enc    TEXT,
    callback_token_hash TEXT NOT NULL UNIQUE,
    active              BOOLEAN NOT NULL DEFAULT true,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 050 numbers and what each one advertises: brand x region (+ district) x inflow source. A call copies the names at its
-- first signal, so later mapping changes leave old calls and stats as they were.
CREATE TABLE virtual_numbers (
    number           TEXT PRIMARY KEY CHECK (number ~ '^[0-9]{8,13}$'),
    brand_id         BIGINT REFERENCES brands (id) ON DELETE SET NULL,
    region_code      TEXT REFERENCES regions (code) ON DELETE SET NULL,
    district         TEXT CHECK (length(district) <= 30),
    inflow_source_id BIGINT REFERENCES inflow_sources (id) ON DELETE SET NULL,
    memo             TEXT NOT NULL DEFAULT '' CHECK (length(memo) <= 200),
    active           BOOLEAN NOT NULL DEFAULT true,
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- One inbound call. caller NULL = number withheld. started_at may be Delphicom's clock; last_signal_at is ours and is
-- what the merge window is measured on. The vendor ids are unique so a resent CDR is applied once.
CREATE TABLE calls (
    id                 BIGSERIAL PRIMARY KEY,
    caller             TEXT CHECK (caller ~ '^[0-9]{3,15}$'),
    virtual_number     TEXT,
    brand_id           BIGINT REFERENCES brands (id) ON DELETE SET NULL,
    brand_name         TEXT,
    brand_source       TEXT CHECK (brand_source IN ('auto', 'manual')),
    region_code        TEXT REFERENCES regions (code) ON DELETE SET NULL,
    region_name        TEXT,
    district           TEXT,
    inflow_source_id   BIGINT REFERENCES inflow_sources (id) ON DELETE SET NULL,
    inflow_source_name TEXT,
    status             TEXT NOT NULL DEFAULT 'ringing' CHECK (status IN ('ringing', 'answered', 'missed', 'unknown')),
    started_at         TIMESTAMPTZ NOT NULL,
    connected_at       TIMESTAMPTZ,
    ended_at           TIMESTAMPTZ,
    in_duration_sec    INT CHECK (in_duration_sec >= 0),
    out_duration_sec   INT CHECK (out_duration_sec >= 0),
    closed_from        TEXT CHECK (length(closed_from) <= 4),
    end_cause          TEXT CHECK (length(end_cause) <= 10),
    answered_phone_id  BIGINT REFERENCES desk_phones (id) ON DELETE SET NULL,
    answered_by        UUID REFERENCES staff (id) ON DELETE SET NULL,
    answered_by_source TEXT CHECK (answered_by_source IN ('auto', 'manual')),
    last_signal_at     TIMESTAMPTZ,
    delphicom_callid   TEXT UNIQUE CHECK (length(delphicom_callid) <= 38),
    delphicom_seq      TEXT UNIQUE CHECK (length(delphicom_seq) <= 38),
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX calls_caller_idx ON calls (caller, id DESC);
CREATE INDEX calls_started_idx ON calls (started_at DESC);
-- The merge's open-call lookup (CallSignals.openCall) and the stale-ring sweep (Retention) read only ringing calls.
CREATE INDEX calls_ringing_idx ON calls (caller, id DESC) WHERE status = 'ringing';

-- Every keyphone a call rang on (a hunt group rolls A -> B -> C), with the desk's staff member at that moment.
CREATE TABLE call_rings (
    call_id  BIGINT NOT NULL REFERENCES calls (id) ON DELETE CASCADE,
    phone_id BIGINT NOT NULL REFERENCES desk_phones (id) ON DELETE CASCADE,
    staff_id UUID REFERENCES staff (id) ON DELETE SET NULL,
    rang_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (call_id, phone_id)
);

-- Accepted vendor signals only (a refused request stores nothing). raw is the received name-value table without the
-- callback token, kept so a failed merge can be replayed.
CREATE TABLE call_events (
    id          BIGSERIAL PRIMARY KEY,
    source      TEXT NOT NULL CHECK (source IN ('delphicom_start', 'delphicom_end', 'centrex_ring')),
    raw         JSONB NOT NULL,
    remote_ip   TEXT NOT NULL,
    call_id     BIGINT REFERENCES calls (id) ON DELETE SET NULL,
    phone_id    BIGINT REFERENCES desk_phones (id) ON DELETE SET NULL,
    result      TEXT NOT NULL CHECK (result IN ('processed', 'rejected', 'failed')),
    error       TEXT,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX call_events_received_idx ON call_events (received_at DESC);

-- The memo on a call (one per call, any staff member may edit) and every earlier text: counselor kept no history.
CREATE TABLE call_memos (
    call_id    BIGINT PRIMARY KEY REFERENCES calls (id) ON DELETE CASCADE,
    body       TEXT NOT NULL CHECK (length(body) <= 2000),
    revision   INT NOT NULL CHECK (revision > 0),
    updated_by UUID REFERENCES staff (id) ON DELETE SET NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE call_memo_revisions (
    call_id    BIGINT NOT NULL REFERENCES calls (id) ON DELETE CASCADE,
    revision   INT NOT NULL CHECK (revision > 0),
    body       TEXT NOT NULL,
    written_by UUID REFERENCES staff (id) ON DELETE SET NULL,
    written_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (call_id, revision)
);

-- CLEANUS orders while CLEANUS still owns them (plan coexistence): attribution only, no booking copy. One row per
-- order, last writer by order version. phone_hash is CLEANUS's HMAC of the customer number; no plaintext arrives.
-- Dropped after the CLEANUS import (M7.3).
CREATE TABLE cleanus_order_links (
    uuid           TEXT PRIMARY KEY CHECK (length(uuid) <= 36),
    version        BIGINT NOT NULL,
    event_id       TEXT NOT NULL CHECK (length(event_id) <= 36),
    event_type     TEXT NOT NULL CHECK (length(event_type) <= 30),
    phone_hash     TEXT CHECK (phone_hash ~ '^[0-9a-f]{64}$'),
    status         TEXT NOT NULL CHECK (length(status) <= 30),
    ordered_at     TIMESTAMPTZ NOT NULL,
    scheduled_date DATE,
    canceled_at    TIMESTAMPTZ,
    deleted_at     TIMESTAMPTZ,
    quote_amount   BIGINT,
    creator_uuid   TEXT CHECK (length(creator_uuid) <= 36),
    creator_name   TEXT CHECK (length(creator_name) <= 30),
    booking_id     UUID REFERENCES bookings (id) ON DELETE SET NULL,
    received_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX cleanus_order_links_phone_idx ON cleanus_order_links (phone_hash);
