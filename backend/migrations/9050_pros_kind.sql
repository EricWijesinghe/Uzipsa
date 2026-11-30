-- What a pros row is: a marketplace partner (every existing row), a DODA team leader (crew), or the one DODA row that
-- owns every worker (pool). Partner routes and partner matching take kind 'partner' only. Existing rows get the
-- default, so the check is added NOT VALID: it holds for every new write without scanning the table under its lock.
ALTER TABLE pros ADD COLUMN kind TEXT NOT NULL DEFAULT 'partner';
ALTER TABLE pros ADD CONSTRAINT pros_kind_check CHECK (kind IN ('partner', 'crew', 'pool')) NOT VALID;
