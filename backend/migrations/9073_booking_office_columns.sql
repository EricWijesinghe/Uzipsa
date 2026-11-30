-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- Office phone orders and the customer intake link. Every column is nullable or defaulted, so existing rows and the
-- app booking path are unchanged. stage carries the office steps inside the -1..3 status contract (status keeps its
-- meaning). version counts edits for optimistic locking. The entry code reuses access_code_enc (0023). The checks and
-- foreign keys are added NOT VALID: they hold for every new write without scanning the table under its lock.
ALTER TABLE bookings
    ADD COLUMN brand_id             BIGINT,
    ADD COLUMN inflow_source_id     BIGINT,
    ADD COLUMN created_by_staff     UUID,
    ADD COLUMN intake_token_hash    TEXT,
    ADD COLUMN intake_expires_at    TIMESTAMPTZ,
    ADD COLUMN intake_submitted_at  TIMESTAMPTZ,
    ADD COLUMN depositor_name       TEXT,
    ADD COLUMN area_pyeong          NUMERIC(6, 1),
    ADD COLUMN area_pyeong_customer NUMERIC(6, 1),
    ADD COLUMN house_state          TEXT,
    ADD COLUMN time_slot            TEXT,
    ADD COLUMN contract_id          BIGINT,
    ADD COLUMN contract_agreed_at   TIMESTAMPTZ,
    ADD COLUMN contract_snapshot    JSONB,
    ADD COLUMN extra_amount         BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN balance_requested_at TIMESTAMPTZ,
    ADD COLUMN balance_collect      TEXT,
    ADD COLUMN legal_dong_code      TEXT,
    ADD COLUMN stage                TEXT,
    ADD COLUMN version              INT NOT NULL DEFAULT 0;
ALTER TABLE bookings ADD CONSTRAINT bookings_brand_id_fkey FOREIGN KEY (brand_id) REFERENCES brands (id) NOT VALID;
ALTER TABLE bookings ADD CONSTRAINT bookings_inflow_source_id_fkey FOREIGN KEY (inflow_source_id) REFERENCES inflow_sources (id) NOT VALID;
ALTER TABLE bookings ADD CONSTRAINT bookings_contract_id_fkey FOREIGN KEY (contract_id) REFERENCES contracts (id) NOT VALID;
ALTER TABLE bookings ADD CONSTRAINT bookings_house_state_check CHECK (house_state IN ('new', 'old', 'occupied')) NOT VALID;
ALTER TABLE bookings ADD CONSTRAINT bookings_time_slot_check CHECK (time_slot IN ('morning', 'afternoon', 'between', 'any')) NOT VALID;
ALTER TABLE bookings ADD CONSTRAINT bookings_balance_collect_check CHECK (balance_collect IN ('toss', 'leader', 'office')) NOT VALID;
ALTER TABLE bookings ADD CONSTRAINT bookings_stage_check
    CHECK (stage IN ('received', 'deposit_guided', 'deposit_confirmed', 'intake_done', 'balance_requested')) NOT VALID;
ALTER TABLE bookings ADD CONSTRAINT bookings_office_values_check
    CHECK (extra_amount >= 0 AND version >= 0 AND area_pyeong > 0 AND area_pyeong_customer > 0) NOT VALID;
ALTER TABLE bookings ADD CONSTRAINT bookings_intake_token_hash_check CHECK (intake_token_hash ~ '^[0-9a-f]{64}$') NOT VALID;
ALTER TABLE bookings ADD CONSTRAINT bookings_legal_dong_code_check CHECK (legal_dong_code ~ '^[0-9]{10}$') NOT VALID;
