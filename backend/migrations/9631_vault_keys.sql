-- M10.4 vault key versions. The current version is the newest one not retired; the developer's rotation adds the
-- next version, rewraps every item key under it and retires the older ones. The key material itself is never stored:
-- it is derived from DATA_KEY and the version number.
CREATE TABLE vault_keys (
    version INT PRIMARY KEY CHECK (version > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    retired_at TIMESTAMPTZ
);
INSERT INTO vault_keys (version) VALUES (1);
