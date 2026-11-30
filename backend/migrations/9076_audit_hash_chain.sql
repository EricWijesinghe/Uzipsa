-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- Tamper evidence for audit_log. The server's database role owns every table, so a REVOKE would not hold: the
-- append-only triggers (0320) stop edits made by mistake, and the hash chain shows an edit made with them switched off.
-- Rows are written without hashes, so the hot path takes no lock, and the hourly retention pass seals them in id order:
-- row_hash = sha256 of the previous row_hash and the row's fields. A daily job copies newly sealed rows offsite
-- (AuditExport), so a later rewrite no longer matches the copy. Sealing is the one update the guard lets through:
-- hashes from NULL to a value with every other field unchanged.
ALTER TABLE audit_log ADD COLUMN prev_hash TEXT, ADD COLUMN row_hash TEXT;

-- jsonb text is canonical, and the time is written in UTC, so the hash does not depend on the session's settings.
CREATE FUNCTION audit_row_hash(prev TEXT, r audit_log) RETURNS TEXT LANGUAGE sql STABLE AS $$
    SELECT encode(sha256(convert_to(jsonb_build_array(prev, r.id, r.actor_role, r.actor_id, r.action, r.target, r.data,
        to_char(r.created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD HH24:MI:SS.US'))::text, 'UTF8')), 'hex')
$$;

CREATE OR REPLACE FUNCTION append_only_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' AND TG_TABLE_NAME = 'audit_log' AND to_jsonb(OLD) ->> 'row_hash' IS NULL
       AND to_jsonb(NEW) ->> 'row_hash' IS NOT NULL
       AND to_jsonb(NEW) - 'prev_hash' - 'row_hash' = to_jsonb(OLD) - 'prev_hash' - 'row_hash' THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END
$$;

-- Seals unsealed rows after the newest sealed one, in id order, up to max_rows. It stops at the first row younger
-- than grace, so a row of a transaction still running when a later id was committed is not skipped over, and seals
-- nothing while a write transaction older than grace is open (an import batch), whose rows would land below the tip.
-- Demo rows (demo_rows) are never sealed: demo clear deletes them. One sealer at a time (transaction advisory lock).
-- Returns the number of rows sealed.
CREATE FUNCTION audit_chain_seal(grace INTERVAL, max_rows INT) RETURNS INT LANGUAGE plpgsql AS $$
DECLARE
    tip      TEXT;
    tip_id   BIGINT;
    r        audit_log;
    h        TEXT;
    sealed   INT := 0;
BEGIN
    PERFORM pg_advisory_xact_lock(hashtext('audit_chain_seal'));
    IF EXISTS (SELECT 1 FROM pg_stat_activity WHERE datname = current_database() AND backend_xid IS NOT NULL
                AND pid <> pg_backend_pid() AND xact_start < now() - grace) THEN
        RETURN 0;
    END IF;
    SELECT a.id, a.row_hash INTO tip_id, tip FROM audit_log a WHERE a.row_hash IS NOT NULL ORDER BY a.id DESC LIMIT 1;
    FOR r IN SELECT * FROM audit_log a WHERE a.row_hash IS NULL AND a.id > COALESCE(tip_id, 0)
               AND NOT EXISTS (SELECT 1 FROM demo_rows d WHERE d.tbl = 'audit_log' AND d.row_key = a.id::text)
             ORDER BY a.id LIMIT max_rows LOOP
        EXIT WHEN r.created_at > now() - grace;
        h := audit_row_hash(tip, r);
        UPDATE audit_log SET prev_hash = tip, row_hash = h WHERE id = r.id;
        tip := h;
        sealed := sealed + 1;
    END LOOP;
    RETURN sealed;
END
$$;

-- Walks the sealed rows in id order. broken_id is the first row whose link or hash does not match (NULL when the
-- chain holds); late counts unsealed rows below the newest sealed one, which the sealer will never reach (demo rows,
-- which are never sealed, aside).
CREATE FUNCTION audit_chain_verify(OUT sealed BIGINT, OUT broken_id BIGINT, OUT late BIGINT) LANGUAGE plpgsql STABLE AS $$
DECLARE
    r    audit_log;
    prev TEXT;
BEGIN
    sealed := 0;
    FOR r IN SELECT * FROM audit_log a WHERE a.row_hash IS NOT NULL ORDER BY a.id LOOP
        IF r.prev_hash IS DISTINCT FROM prev OR r.row_hash <> audit_row_hash(r.prev_hash, r) THEN
            broken_id := r.id;
            EXIT;
        END IF;
        prev := r.row_hash;
        sealed := sealed + 1;
    END LOOP;
    SELECT count(*) INTO late FROM audit_log a
     WHERE a.row_hash IS NULL AND a.id < (SELECT max(b.id) FROM audit_log b WHERE b.row_hash IS NOT NULL)
       AND NOT EXISTS (SELECT 1 FROM demo_rows d WHERE d.tbl = 'audit_log' AND d.row_key = a.id::text);
END
$$;
