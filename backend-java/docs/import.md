# Importing the old company systems (M7.1)

Developer-only. Moves brain, CLEANUS and counselor records into Uzipsa on the production server. Dumps and staged rows
never leave the server; tests use synthetic fixtures only (`api/src/test/resources/import/`).

## What lands where now

| Source | Into existing Uzipsa tables | Staged only, reported as pending target |
|---|---|---|
| brain | `orders` → `bookings` (`channel=import`, `payment_mode=offline`, `pre_v1`) + `users` (by phone) + `booking_aliases` (order_number) | users (staff/crew), worker days, order_worker, A/S, add-ons, wallets, leads, tags, UTM |
| CLEANUS | DODA-only `orders` → `bookings` + `users` + aliases (order_no, uuid); `order_message_logs` → `message_archive` | members, leader assignments, bank accounts, status history, expenses, signs, files, templates, tags |
| counselor | nothing yet | calls, rings, memos, events, recordings, cleanus_orders, inquiries, master data |

Money is paid-only: `paid_amount` counts only confirmed deposits and balances. No `payments`, outbox, case, points,
settlement or payout row is written. brain status uses the main flags only until M7.4's full flag table.

## Operator steps (owner, on the server)

1. Get read-only `mysqldump` files from DODA. Upload over `scp` to `/opt/malkkeum/import/<source>.sql.gz`
   (`brain`, `cleanus`, `counselor`). Folder: `sudo install -d -m 700 /opt/malkkeum/import`.
2. Note each dump's hash: `sha256sum /opt/malkkeum/import/brain.sql.gz`.
3. Console, signed in as owner with the password step-up: queue host job `import` with arg `brain`
   (`POST /v1/admin/host/jobs {"kind":"import","arg":"brain"}`). Wait until it is `ok` (a big dump takes minutes).
4. `POST /v1/admin/import/batches {"source":"brain","job_id":"<job id>","dump_sha256":"<hash>"}` stages the dump.
5. `POST /v1/admin/import/batches/<id>/dry-run {"service_code":"<service>"}`. CLEANUS also needs
   `"cleanus_company_id":<DODA id>` and `"cleanus_aes_keys":"<version>=<base64 AES key>"` (CLEANUS `CRYPTO_AES_KEY`;
   sent with this request only, never stored). Without the key, CLEANUS rows are flagged and not imported.
6. Read `summary_ko` and `report` (counts per source table, monthly money, orphans, duplicates, unknown values).
   Anything under `blocking` must be fixed first.
7. `POST .../approve {"report_hash":"<report_hash>"}`, then `POST .../commit` (CLEANUS: the same `cleanus_aes_keys`).
   The commit re-plans and refuses if the report changed; it needs migrations 9030/9031 (eco/m0-5) on the server.
8. Wrong result: `POST .../revert` (the newest committed batch first).
9. For a fresh dump later (delta), repeat 1-7: unchanged rows are skipped, changed rows updated, missing rows tombstoned.
10. Done: queue host job `import` with arg `stop` (removes the MySQL containers; dumps older than 30 days are shredded).
