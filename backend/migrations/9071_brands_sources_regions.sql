-- Reporting dimensions of the office: DODA's sub-brands (the app brand stays the Brand.brandName setting), where a
-- customer came from, and the service regions with the legal-dong code prefixes each one covers. Rows are switched off
-- (active false), never deleted, so old bookings keep their brand and source.
CREATE TABLE brands (
    id         BIGSERIAL PRIMARY KEY,
    name       TEXT NOT NULL UNIQUE CHECK (btrim(name) <> ''),
    active     BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE inflow_sources (
    id         BIGSERIAL PRIMARY KEY,
    name       TEXT NOT NULL UNIQUE CHECK (btrim(name) <> ''),
    active     BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE regions (
    code   TEXT PRIMARY KEY CHECK (code ~ '^[a-z0-9_-]{1,40}$'),
    name   TEXT NOT NULL CHECK (btrim(name) <> ''),
    sort   INT NOT NULL DEFAULT 0,
    active BOOLEAN NOT NULL DEFAULT true
);

CREATE TABLE region_dongs (
    region_code TEXT NOT NULL REFERENCES regions (code) ON DELETE CASCADE,
    dong_prefix TEXT NOT NULL CHECK (dong_prefix ~ '^[0-9]{2,10}$'),
    PRIMARY KEY (region_code, dong_prefix)
);
CREATE INDEX region_dongs_prefix_idx ON region_dongs (dong_prefix);
