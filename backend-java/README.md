# backend-java

Java 21 port of `backend/crates/api` (plan: `00-plan.md` in the handover set). The Rust server stays in production until
this one passes parity. Nothing under `backend/` or `app/` is changed; the build reads `backend/migrations` read-only.

Status: phase 0 skeleton. Implemented: config from the same env vars (all `config.rs` rules), sqlx-compatible
migration runner on the unchanged SQL files, `/health`, `/ready`, `GET /v1/config`, error envelope (ApiError and framework
codes), request ids, CORS (tower-http behaviour), feature-flag/maintenance enforcement with `x-brand-version`, Dockerfile,
12 MiB body limit (413), Tomcat set to accept what hyper accepts with container rejections answered as the JSON envelope,
JVM and DB session forced to UTC (checked at startup), no CLI args to Spring, one-line fatal startup log.
Phase 1 (security primitives, `api/.../security`): field encryption v1 + legacy read, DATA_KEY digests, Argon2id PHC,
HS256 JWT with kid/epoch/rotation, refresh tokens and socket tickets, OTP hash, TOTP, recovery/owner/setup codes, signed
file URLs, Rust's IP text forms, the rate limiter (wired as a filter) and lockout SQL, `Idempotency-Key` replay (a filter
for handlers marked `@Replayable`). Golden vectors in `api/src/test/resources/vectors/` come from the Rust code itself.
Phase 3 (read-only public surface, `api/.../routes`, `api/.../integrations`): `/v1/setup`, `/v1/brand` + manifests,
services, slots, quote estimate, content, guest feed, `/v1/public/*`, both policies, features, service groups, payment
methods, receipt options, SEO pages (`/c/…`, sitemap, robots, notices, verification files), app links, `tls-ask`,
`/v1/openapi.json`, the `sign_json` response layer and the integration keys' read path (env + console sections).
Uzipsa edition: no AI features, Toss only. Toss is the only gateway (dev mode answers under `tosspayments`, Rust says
`portone`), a saved PortOne section is never applied, `uses_portone` reads "not used" and PortOne cash receipts are off;
these differ from the Rust server only where PortOne is configured. `SYNCED_FROM` names the Rust commit this tree matches.

## Layout

| Path | What |
|---|---|
| `domain/` | Pure business rules, one class per `crates/domain` module (`malkkeum.domain.*`); unit tests ported case for case, plus Rust-written golden vectors |
| `api/` | Spring Boot 4 app. `Main` handles the CLI, loads config, migrates, then starts Spring |
| `api/.../security/` | crypto.rs, auth.rs, totp.rs, owner.rs, lockout.rs, ratelimit.rs, idempotency.rs (+ `Ip`, `Jwt`, `Codec`) |
| `api/.../core/Sql` | Runs SQL written as in the Rust file (`$1` placeholders, repeats rebound) on JdbcClient |
| `api/.../migrate/SqlxMigrator` | sqlx 0.8.6 `Migrator::run` (same `_sqlx_migrations`, SHA-384, advisory lock, `-- no-transaction`) |
| `contract/` | Black-box HTTP suite. Targets any server by URL (`CONTRACT_BASE_URL`); `ParityTest` diffs two servers |
| `docker/` | `Dockerfile` (context = repo root), `api` sh wrapper installed as `/usr/local/bin/api` |

## Build and test (this machine: toolchain and output on G:)

```sh
export JAVA_HOME=G:/tools/jdk-21 GRADLE_USER_HOME=G:/cache/gradle BACKEND_JAVA_BUILD_DIR=G:/build/backend-java
cd backend-java
./gradlew --project-cache-dir G:/build/backend-java/.gradle-project build          # compile + unit tests + api.jar
TEST_DATABASE_URL=postgres://postgres:...@localhost:5433/<scratch db> ./gradlew :api:test   # + migrator DB test (wipes that DB)
```

Without `BACKEND_JAVA_BUILD_DIR`, output goes to `build/` as usual.

## Contract suite against either server

```sh
CONTRACT_BASE_URL=http://127.0.0.1:18080 ./gradlew :contract:test                     # Java (or Rust) server under test
CONTRACT_BASE_URL=http://127.0.0.1:18080 CONTRACT_REFERENCE_URL=http://127.0.0.1:18081 ./gradlew :contract:test   # + parity diff
```

For `ParityTest`, start both servers with the same `DATA_KEY`, `JWT_SECRET`, `PUBLIC_BASE_URL` and `ALLOWED_ORIGINS`,
and a high `RATE_GENERAL_PER_MIN` (the suite sends a few hundred requests a minute).
The phase 0 cases want each server on its own freshly migrated database; the public-surface cases want both on one
seeded database (Rust startup + `api demo load` + content and settings). `CONTRACT_ADMIN_TOKEN` (a staff-admin bearer
signed with the shared `JWT_SECRET`) adds the admin-only `/v1/openapi.json` case. Build the jar with
`-PrustBackend=<rust backend dir>` when the reference server is built from another checkout, so both serve the same spec.
