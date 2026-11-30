# Importing the old company systems (M7.1)

Developer-only. Moves brain, CLEANUS and counselor records into Uzipsa on the production server. Dumps and staged rows
never leave the server; tests use synthetic fixtures only (`api/src/test/resources/import/`).

## What lands where now

| Source | Into existing Uzipsa tables | Staged only, reported as pending target |
|---|---|---|
| brain | `orders` → `bookings` (`channel=import`, `payment_mode=offline`, `pre_v1`) + `users` (by phone) + `booking_aliases` (order_number) | users (staff/crew), worker days, order_worker, A/S, add-ons, wallets, leads, tags, UTM |
| CLEANUS | DODA-only `orders` → `bookings` + `users` + aliases (order_no, uuid); `order_message_logs` → `message_archive` | members, leader assignments, bank accounts (ids only, no numbers), status history, expenses, signs, files (names only), templates, tags |
| counselor | nothing yet | calls, rings, memos, events, recordings, cleanus_orders, inquiries, master data |

Only listed columns are staged (`Source.java`), never credentials, bank account numbers or file contents, and for
CLEANUS only rows of DODA's company: the filter runs in the source `SELECT`, so no other company's row reaches this
database or its backups. Pending-target rows stay staged after commit for Phase 1-3; mapped rows are deleted.

Money is paid-only: `paid_amount` counts only confirmed deposits and balances; the report's monthly `paid` leaves out
cancelled bookings (counted apart). Quotes and consultation notes go into the booking's estimate and team memo; there is
no separate quote or payment row. No `payments`, outbox, case, points, settlement or payout row is written. brain
status uses the main flags only until M7.4's full flag table (reported as `brain_status_provisional`); M7.4 bumps
`Transform.VERSION`, and the next delta re-maps every imported row.

Imported bookings are staff-only: the customer app neither lists nor opens them until the old systems are shut down.
A delta never overwrites a booking the app changed after its import, nor one whose customer was erased; such rows are
reported as dropped (`changed_in_app`, `customer_erased`, `booking_gone`). A revert keeps a customer it created when
anything now refers to that account (sign-in, address, coupon, consent) and counts it as `users_kept` in the audit log.

## Operator steps (owner, on the server)

1. Get read-only dumps from DODA, made with exactly
   `mysqldump --single-transaction --no-tablespaces <database> | gzip > <source>.sql.gz`:
   one database named on its own, **no** `--databases`/`--all-databases` (those add `CREATE DATABASE`/`USE`, the dump
   then loads outside the `src` schema and the dry run blocks on `mapped_table_missing`), and keep the default
   `--tz-utc` (the import reads times back in KST). Upload over `scp` to `/opt/malkkeum/import/<source>.sql.gz`
   (`brain`, `cleanus`, `counselor`). Folder: `sudo install -d -m 700 /opt/malkkeum/import`.
2. Note each dump's hash: `sha256sum /opt/malkkeum/import/brain.sql.gz`. The import job hashes the file it loads; staging
   refuses a different hash (`import_dump_sha256_mismatch`).
3. Console, signed in as owner with the password step-up: queue host job `import` with arg `brain`
   (`POST /v1/admin/host/jobs {"kind":"import","arg":"brain"}`). Wait until it is `ok` (a big dump takes minutes).
4. `POST /v1/admin/import/batches {"source":"brain","job_id":"<job id>","dump_sha256":"<hash>"}` stages the dump.
   CLEANUS also needs `"cleanus_company_id":<DODA id>` here: only that company's rows are copied.
5. `POST /v1/admin/import/batches/<id>/dry-run {"service_code":"<service>"}`. CLEANUS also needs
   `"cleanus_aes_keys":"<version>=<base64 AES key>"` (CLEANUS `CRYPTO_AES_KEY`; sent with this request only, never
   stored). Without the key, CLEANUS rows are flagged and not imported.
6. Read `summary_ko` and `report` (counts per source table, monthly money, orphans, duplicates, unknown values).
   Anything under `blocking` must be fixed first (also a mapped table missing or empty in the dump, or an entity whose
   source count does not match what was staged).
7. `POST .../approve {"report_hash":"<report_hash>"}`, then `POST .../commit` (CLEANUS: the same `cleanus_aes_keys`).
   The commit re-plans and refuses if the report changed; it needs migrations 9030/9031 (eco/m0-5) on the server.
8. Wrong result: `POST .../revert` (the newest committed batch first).
9. For a fresh dump later (delta), repeat 1-7: unchanged rows are skipped, changed rows updated, missing rows tombstoned.
10. Done: queue host job `import` with arg `stop` right after staging (removes the MySQL containers and their
    passwords). Every import job also shreds dumps older than 30 days.

Each source commits in one transaction and is reverted as one batch: the report hash is checked against the whole
batch, so a partial commit cannot happen.
