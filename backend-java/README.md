# backend-java

Java 21 port of `backend/crates/api` (plan: `00-plan.md` in the handover set). The Rust server stays in production until
this one passes parity. Nothing under `backend/` or `app/` is changed; the build reads `backend/migrations` read-only.

Status: phase 0 skeleton. Implemented: config from the same env vars (all `config.rs` rules), sqlx-compatible
migration runner on the unchanged SQL files, `/health`, `/ready`, `GET /v1/config`, error envelope (ApiError and framework
codes), request ids, CORS (tower-http behaviour), feature-flag/maintenance enforcement with `x-brand-version`, Dockerfile,
12 MiB body limit (413), Tomcat set to accept what hyper accepts with container rejections answered as the JSON envelope,
JVM and DB session forced to UTC (checked at startup), no CLI args to Spring, one-line fatal startup log.
Phase 1 (security primitives, `api/.../security`): field encryption v1 + legacy read, DATA_KEY digests, Argon2id PHC,
HS256 JWT with kid/epoch/rotation, refresh tokens and socket tickets, OTP hash, owner reset/setup codes, signed
file URLs, Rust's IP text forms, the rate limiter (wired as a filter) and lockout SQL, `Idempotency-Key` replay (a filter
for handlers marked `@Replayable`). Golden vectors in `api/src/test/resources/vectors/` come from the Rust code itself.
Phase 3 (read-only public surface, `api/.../routes`, `api/.../integrations`): `/v1/setup`, `/v1/brand` + manifests,
services, slots, quote estimate, content, guest feed, `/v1/public/*`, both policies, features, service groups, payment
methods, receipt options, SEO pages (`/c/…`, sitemap, robots, notices, verification files), app links, `tls-ask`,
`/v1/openapi.json`, the `sign_json` response layer and the integration keys' read path (env + console sections).
Phase 4 (auth, `api/.../routes`): phone sign-in codes (rate limits per number, address, network and the global ceiling,
attempt limits, the store-review fixed code), Kakao/Naver/Google/Apple sign-in and Apple's server notifications, staff
password sign-in, the password step-up (`POST /v1/auth/staff/step-up`, token sent as `X-Step-Up`), the owner gate, owner
account routes, the owner password reset by server code (`/v1/auth/staff/owner-reset` and `api owner-reset`), staff
invites and SMS-code resets, staff accounts in the console, first-owner setup, refresh rotation with reuse detection,
sessions, sign-out, and the socket ticket. The Rust-era two-factor routes, `X-Owner-Totp` and the server approval code
stay gone (404, as on the Rust server); M1.2 adds Java-only staff factors (`routes/StaffMfaRoutes`, `security/Totp`,
`security/WebAuthn`), off unless a staff member adds one.
Phase 5, chat and live events (`api/.../realtime`, `routes/ChatRoutes`, `routes/UploadRoutes`, `uploads/ImageMeta`,
`integrations/Push`, `integrations/SmsOutbox`, `i18n`): consultation chat, photo uploads (EXIF/GPS stripped) served
only by signed links, the `/v1/ws` socket (tickets, ping/reap, 1008 on an ended session, 1012 on drain), the cross-node
bus on `LISTEN malkkeum_events` (Rust and Java nodes exchange events), the notification outbox with push and AlimTalk/SMS
fallback, the text outbox, inbox translations.
Phase 8 (`api/.../backup`, `api/.../keys`, `api/.../jobs`): the MKB1 offsite backup format (byte-compatible both ways),
S3 transport with hand-written SigV4 and IMDSv2 role credentials, `api backup-upload|backup-fetch|backup-list|backup-seal|
backup-open`, the MKK1 keys bundle with `api keys-open` and `/v1/admin/keys/*`, the job runner (one replica per pass via
`pg_try_advisory_lock(hashtext('job:<name>'))` on its own connection), and the settings_refresh and retention jobs
(`jobs.Scheduler`, started only by `Main`). The other Rust jobs land with their modules (see `SYNCED_FROM`).
Uzipsa edition: no AI features, Toss only. Toss is the only gateway (dev mode answers under `tosspayments`, Rust says
`portone`), a saved PortOne section is never applied, `uses_portone` reads "not used" and PortOne cash receipts are off;
these differ from the Rust server only where PortOne is configured. `SYNCED_FROM` names the Rust commit this tree matches.

Phase 9 (hardening harness): `RouteTableTest` reads the Rust router source itself (`RustRoutes` follows `routes::router`
through nest, merge, router functions and `let` bindings) and requires exactly those method + path pairs here, with HEAD
only riding on GET; `ServedSpecTest` checks the served spec is the Rust file with only the title replaced, written as
serde_json writes it. `parity/replay/` is the differential replay of every Rust operation against both servers (see its
README; the last report is `parity/replay/report.md`). `contract`'s `StopDrainTest` runs `docker stop` against a Rust and
a Java image with an open WebSocket, a held request and a held job pass. SIGTERM and Ctrl+C now exit 0 after the graceful
close (the JVM default was 143), and the job loops stop after the port closed and requests drained, as in Rust.

## Parity exceptions (on purpose)

- **Replay of a stored 4xx** (`Idempotency-Key`): Rust stores the response before `error_envelope` runs, so an axum
  rejection is stored (and replayed under `content-type: application/json`) as axum's plain text. Java stores the same
  text where it is known: a missing JSON content type (415), an empty body, a body that is no JSON value and text after
  the value (400, serde_json's message with its line and column). For serde's data errors (422) and syntax errors inside
  a value Java stores the envelope the first answer had (`{"error":{"code":"invalid_body"}}`). Status and the
  `idempotent-replayed: true` header always match. Pinned by `ReplayableAppTest`; the fix belongs in Rust (store the
  enveloped body).
- `/metrics` counts and latencies are per process (the replay compares names and labels, not values).
- **Upload memory**: before a byte of the body is read, `POST /v1/uploads` checks the daily quota (429
  `upload_quota`) and takes one of 8 in-flight places (`UploadRoutes.MAX_UPLOADS_IN_FLIGHT`, the same cap as Rust's
  `IN_FLIGHT`), so at most 8 part files exist at once. It streams the first multipart field to a part file in
  `UPLOAD_DIR` (at most the 10 MiB image limit is written; nothing after the field is read), then at most three uploads
  at once read it back, strip and store it (`UploadRoutes.MAX_IMAGES_IN_MEMORY`, Java only). An upload that finds no
  place or slot within 15 s gets 429 `rate_limited`. Without this a burst of 12 MiB bodies exhausted the 208 MiB heap
  (`UploadsContractTest` sends 16 at once: all 400 file_too_large on both).

Build, test, release and rollback steps for the handover are in `docs/runbook.md`; `docs/module-map.md` and
`docs/test-map.md` (generated by `parity/maps.py`) map the Rust files and tests to the Java ones.

## Layout

| Path | What |
|---|---|
| `domain/` | Pure business rules, one class per `crates/domain` module (`malkkeum.domain.*`); unit tests ported case for case, plus Rust-written golden vectors |
| `api/` | Spring Boot 4 app. `Main` handles the CLI, loads config, migrates, then starts Spring |
| `api/.../security/` | crypto.rs, auth.rs (+ the request extractors in `Guard`), owner.rs, routes/staff_stepup.rs's gate (`StepUp`), lockout.rs, ratelimit.rs, idempotency.rs (+ `Ip`, `Jwt`, `Codec`) |
| `api/.../core/Sql` | Runs SQL written as in the Rust file (`$1` placeholders, repeats rebound) on JdbcClient |
| `api/.../migrate/SqlxMigrator` | sqlx 0.8.6 `Migrator::run` (same `_sqlx_migrations`, SHA-384, advisory lock, `-- no-transaction`) |
| `api/.../backup/` | backup.rs: `Mkb1` (stream format), `S3` (SigV4, IMDSv2, objects, listing, retention), `BackupCli` (the `backup-*` commands) |
| `api/.../keys/`, `routes/KeysRoutes` | keys_bundle.rs and routes/keys.rs (MKK1, `keys-open`) |
| `api/.../jobs/` | jobs.rs (`Jobs`, `JobMetrics`), the timer loops (`Scheduler`), retention.rs (`Retention`); partner deletion in `privacy/` |
| `contract/` | Black-box HTTP suite. Targets any server by URL (`CONTRACT_BASE_URL`); `ParityTest` diffs two servers; `ReplayTest` (differential replay) and `StopDrainTest` |
| `parity/replay/` | Replay corpus generator (from the Rust source), overrides, the launcher and the last report |
| `parity/soak/` | Memory soak and Rust vs Java load run of the images under the production container limits (`run.sh`, the Node load generator `load.mjs`, `gc_summary.py`); results in `docs/soak-and-performance.md` |
| `docker/` | `Dockerfile` (context = repo root), `api` sh wrapper installed as `/usr/local/bin/api` |

## Build and test (this machine: toolchain and output on E:)

Build every test run with `-PrustBackend=<Uzipsa no-2FA backend tree>`: the route table test reads that tree's
`openapi.json` and fails (it does not skip) on a spec that still has two-factor routes; the ops status page reports that
tree's workspace version.

```sh
export JAVA_HOME=E:/tools/jdk-21 GRADLE_USER_HOME=E:/cache/gradle BACKEND_JAVA_BUILD_DIR=E:/build/java-port
cd backend-java
./gradlew -PrustBackend=<Rust backend export> build          # compile + unit tests + api.jar
TEST_DATABASE_URL=postgres://postgres:...@localhost:5433/<scratch db> ./gradlew :api:test   # + migrator DB test (wipes that DB)
```

Without `BACKEND_JAVA_BUILD_DIR`, output goes to `build/` as usual.

## Differential replay and stop/drain

```sh
# both servers on clones of one seeded template, every Rust operation, report in parity/replay/report.md
RUST_BIN=<Rust api binary> JAVA_JAR=<api.jar> RUST_BACKEND=<Rust backend dir> PG=postgres://postgres@127.0.0.1:5434   PSQL=psql JAVA=java GRADLE=./gradlew bash parity/replay/run.sh
# docker stop against both images (each gets its own network and Postgres)
STOP_IMAGES=rust=<rust image>,java=<java image> CONTRACT_JWT_SECRET=<32+ bytes> ./gradlew :contract:test --tests '*StopDrainTest'
# soak / load run of one image (Docker, Node 22+): own network and Postgres 17, 512 MB cap, 1,000 sockets + mixed load
SEED_IMAGE=<rust image> WORK=<out dir> DURATION_S=7200 RATE=50 BACKUP_EVERY_S=1800 bash parity/soak/run.sh java-soak <java image>
```

## Contract suite against either server

```sh
CONTRACT_BASE_URL=http://127.0.0.1:18080 ./gradlew :contract:test                     # Java (or Rust) server under test
CONTRACT_BASE_URL=http://127.0.0.1:18080 CONTRACT_REFERENCE_URL=http://127.0.0.1:18081 ./gradlew :contract:test   # + parity diff
```

The auth suites (the Rust `tests/auth*.rs`, `staff_stepup.rs`, `owner_account.rs`, `staff_sms.rs`, `realtime_ticket.rs`
ported, plus role guards, cross-server tokens and auth parity) need `CONTRACT_DATABASE_URL` (the servers' scratch
database: each test empties the account tables) and `CONTRACT_JWT_SECRET`. Run both servers with `DEV_MODE=1` and
high `RATE_LIMIT_AUTH_PER_MIN` / `RATE_LIMIT_GENERAL_PER_MIN`. With DEV_MODE on, `GET /v1/payments/methods` differs on
purpose (the Rust dev fake offers PortOne; this edition is Toss only).

For `ParityTest`, start both servers with the same `DATA_KEY`, `JWT_SECRET`, `PUBLIC_BASE_URL` and `ALLOWED_ORIGINS`,
and a high `RATE_GENERAL_PER_MIN` (the suite sends a few hundred requests a minute).
The phase 0 cases want each server on its own freshly migrated database; the public-surface cases want both on one
seeded database (Rust startup + `api demo load` + content and settings). `CONTRACT_ADMIN_TOKEN` (a staff-admin bearer
signed with the shared `JWT_SECRET`) adds the admin-only `/v1/openapi.json` case. Build the jar with
`-PrustBackend=<rust backend dir>` when the reference server is built from another checkout, so both serve the same spec.
