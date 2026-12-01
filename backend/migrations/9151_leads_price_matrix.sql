-- M2.6 leads and the phone-quote price matrix (routes LeadRoutes, PriceMatrixRoutes, behind feature.leads).
-- price_matrix is the counselor desk's price table (brand x region x inflow source) with brain's service dimension.
-- A NULL dimension matches any value, and the most specific row wins (region, then brand, then source), so brain rows
-- (region x service only) and counselor rows (brand x region x source) live in one table. Rows are switched off, not
-- deleted, like brands. Prices are whole won.
CREATE TABLE price_matrix (
    id               BIGSERIAL PRIMARY KEY,
    brand_id         BIGINT REFERENCES brands (id) ON DELETE RESTRICT,
    region_code      TEXT REFERENCES regions (code) ON DELETE RESTRICT,
    inflow_source_id BIGINT REFERENCES inflow_sources (id) ON DELETE RESTRICT,
    service          TEXT NOT NULL DEFAULT 'move_in' CHECK (service ~ '^[a-z0-9_]{1,40}$'),
    price_per_pyeong BIGINT NOT NULL CHECK (price_per_pyeong > 0 AND price_per_pyeong <= 10000000),
    active           BOOLEAN NOT NULL DEFAULT true,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX price_matrix_combo ON price_matrix (COALESCE(brand_id, 0), COALESCE(region_code, ''), COALESCE(inflow_source_id, 0), service);

-- Size bands of one row: the first band whose max_pyeong (inclusive) covers the size, NULL = open top band. A size
-- above every band, or a row without bands, is priced at 1.000. Six decimals so a band imported as an absolute
-- per-pyeong price (brain: band price / row price) gives back the same whole won for row prices under 1,000,000.
CREATE TABLE price_tiers (
    matrix_id  BIGINT NOT NULL REFERENCES price_matrix (id) ON DELETE CASCADE,
    max_pyeong INT CHECK (max_pyeong IS NULL OR max_pyeong > 0),
    multiplier NUMERIC(9, 6) NOT NULL CHECK (multiplier > 0)
);
CREATE INDEX price_tiers_matrix_idx ON price_tiers (matrix_id);

-- Multipliers shared by every row (counselor V5). Condition codes are bookings.house_state. The rows are fixed, only
-- the multiplier changes. old has no counselor value and starts neutral.
CREATE TABLE price_adjustments (
    kind       TEXT NOT NULL CHECK (kind IN ('condition', 'housing')),
    code       TEXT NOT NULL CHECK (code ~ '^[a-z_]{1,30}$'),
    multiplier NUMERIC(5, 3) NOT NULL CHECK (multiplier > 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (kind, code)
);
INSERT INTO price_adjustments (kind, code, multiplier) VALUES
    ('condition', 'new', 1.000),
    ('condition', 'old', 1.000),
    ('condition', 'occupied', 1.150),
    ('housing', 'apartment', 1.000),
    ('housing', 'villa', 1.050),
    ('housing', 'detached', 1.120),
    ('housing', 'commercial', 0.950);

-- Fixed-price extras added after the multipliers (brain additional_options).
CREATE TABLE price_addons (
    code       TEXT PRIMARY KEY CHECK (code ~ '^[a-z0-9_]{1,40}$'),
    name       TEXT NOT NULL CHECK (btrim(name) <> ''),
    price      BIGINT NOT NULL CHECK (price >= 0 AND price <= 100000000),
    active     BOOLEAN NOT NULL DEFAULT true,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Public lead forms and the office's shared lead pool (brain consultation, commercial and blind tables). payload holds
-- the form answers, options the chosen add-ons with their price at the time, estimate the matrix total (NULL without
-- a matching row). Staff ids carry no foreign key, like audit_log. ip_hash is a keyed digest, never the address.
-- third_party_at: when the customer agreed to their blind/internet request going to the outside partner (제3자 제공);
-- the hand-off CSV carries only those rows.
CREATE TABLE leads (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    kind             TEXT NOT NULL CHECK (kind IN ('callback', 'text_estimate', 'commercial', 'blind', 'survey', 'internet')),
    phone            TEXT NOT NULL,
    name             TEXT,
    payload          JSONB NOT NULL DEFAULT '{}'::jsonb,
    options          JSONB NOT NULL DEFAULT '[]'::jsonb,
    estimate         BIGINT,
    status           TEXT NOT NULL DEFAULT 'new' CHECK (status IN ('new', 'contacted', 'handed_off', 'converted', 'closed')),
    assigned_to      UUID,
    handled_by       UUID,
    note             TEXT,
    booking_id       UUID REFERENCES bookings (id) ON DELETE SET NULL,
    brand_id         BIGINT REFERENCES brands (id) ON DELETE RESTRICT,
    inflow_source_id BIGINT REFERENCES inflow_sources (id) ON DELETE RESTRICT,
    ip_hash          TEXT,
    third_party_at   TIMESTAMPTZ,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX leads_pool_idx ON leads (status, created_at DESC);
CREATE INDEX leads_phone_idx ON leads (phone);
