-- M10.4 company vault: shared logins, authenticator seeds, notes and documents. Every item has its own 256-bit key
-- (DEK); its secret is AES-256-GCM with the AAD vault_items:<id>:<field>, and the DEK is stored wrapped by the vault
-- key of key_version (derived from DATA_KEY on the server). A deleted item keeps only its row for the audit trail: its
-- ciphertext and wrapped key are cleared. Additive: a server from before never reads these tables.
CREATE TABLE vault_items (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    kind TEXT NOT NULL CHECK (kind IN ('login', 'totp', 'note', 'document')),
    title TEXT NOT NULL,
    url TEXT,
    username TEXT,
    file_name TEXT,
    secret_ct TEXT,
    dek_wrapped TEXT,
    key_version INT NOT NULL,
    upload_id TEXT,
    dev_item BOOLEAN NOT NULL DEFAULT false,
    created_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    CHECK (deleted_at IS NOT NULL OR dek_wrapped IS NOT NULL)
);
CREATE INDEX vault_items_live ON vault_items (updated_at DESC) WHERE deleted_at IS NULL;

-- Who below the sharing admin sees an item: a rank (role: admin|staff|team), one crew leader (crew: pros id) or one
-- staff account (staff: staff id).
CREATE TABLE vault_shares (
    item_id UUID NOT NULL REFERENCES vault_items (id) ON DELETE CASCADE,
    scope TEXT NOT NULL CHECK (scope IN ('role', 'crew', 'staff')),
    ref TEXT NOT NULL,
    PRIMARY KEY (item_id, scope, ref)
);
CREATE INDEX vault_shares_ref ON vault_shares (scope, ref);
