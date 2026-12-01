# Differential replay (phase 9)

Every operation the Rust server mounts is sent to Rust and to Java, and the answers are compared. Both servers run
side by side, each on its own clone of one seeded template database (`CREATE DATABASE … TEMPLATE`), so the same
request sequence meets the same state on each side.

| File | What |
|---|---|
| `gen_corpus.py` | Reads the Rust source: walks `routes::router` (nest, merge, router functions, `let` bindings), and for each route reads the handler's extractors (role, `Json<T>`, `Query<T>`, multipart, raw body, `replayable`) and the request structs (serde `flatten`, `default`, `Option`, `rename`, `rename_all`, enums) to write a sample body with the required fields. Output: `corpus.json` (generated each run, not committed) |
| `overrides.json` | Hand corrections: bodies, queries, URIs, extra cases, normalisation patterns, run order (`last`), skips with a reason, and `explained` differences with the reason |
| `run.sh` | Builds the template (Rust migrates and seeds it, `api demo load`, the replay owner), clones it twice, starts both servers, generates the corpus, runs `contract`'s `ReplayTest`, stops the servers by PID and drops the databases |
| `report.md` | The last run's report: summary, every unexplained and explained difference, and every operation with each case's statuses |

## Cases per operation

`anon` (no token), `wrong-role` (the main refusal: customer for staff routes, pro for customer routes, a non-owner admin
for owner routes, a consultant for admin routes), `bad-json` (body `{`), `missing` (a uuid no row has), `happy` (the
role's identity, the generated or overridden body), `method-<M>` (a method the path does not mount: 405 and the `allow`
header are the live route table on both servers), `head` (HEAD for every GET), plus any `cases` in `overrides.json`.

Order: all GETs, then every refusal of every write, then the happy writes (PUT/PATCH/POST, then DELETE), then the ones
marked `last` (they end an identity or the data the rest uses: sign-out-all, owner transfer, account deletion, demo clear).

## Normalisation (everything else is compared byte for byte)

- Status code, and these headers: `content-type`, `cache-control`, `allow`, `x-next-cursor`, `idempotent-replayed`,
  `content-disposition`, `location`, `retry-after`, `www-authenticate`, `vary`, `x-brand-version`, CORS headers and the
  security headers. Not compared: `date`, `x-request-id`, `connection` (Tomcat closes after some 4xx; recorded in
  `Target.knownConnectionClose`), `content-length` (follows from the body bytes, which are compared).
- Body text: uuids that no seeded row had become `<uuid#n>` (numbered by first appearance in that body, so "the same new
  id twice" stays visible); RFC 3339 timestamps at or after the run start minus five minutes become `<ts>` (seeded
  timestamps are identical on both sides and stay); JWTs become `<jwt>`; `exp`/`sig` of signed file links become `<sig>`;
  plus per-operation regexes from `overrides.json` (`normalise`: each capturing group becomes `<n>`).

## Intentional differences (Rust-only behaviour kept out of the Java server, with the reason)

In the replay, `explained` holds six: the Solapi card test answers extra fields (`dead_letters`, the check details) that Rust never had, `GET /v1/admin/domains #happy`, `GET /v1/admin/pros #happy` and `GET /v1/admin/bookings/{id} #happy` (the work host, pro kind and office rows below), and the two customer exports `GET /v1/me/export #happy` and `GET /v1/admin/privacy/customers/{id}/export #happy` (the intake record and leads rows below). The others differ by design and are outside the corpus:

| Where | Rust | Java | Why |
|---|---|---|---|
| Replay of a stored 4xx under `Idempotency-Key` | the raw axum rejection text under `content-type: application/json` (not JSON) | axum's text where it is known (415, empty body, no JSON value, trailing text); the enveloped body for serde's 422 and syntax errors inside a value | Rust stores the response before `error_envelope` runs; the fix belongs in Rust. Status and `idempotent-replayed` match (`ReplayableAppTest`) |
| `GET /v1/payments/methods` with `DEV_MODE=1` | the dev fake offers PortOne | Toss only | Uzipsa is Toss only; production never runs dev mode |
| A saved PortOne integration section | applied | never applied, `uses_portone` reads not used | Uzipsa has no PortOne; differs only on an install that has PortOne keys |
| `GET /v1/admin/domains` (and the checklist and retire answers) | no `work_host_dns` checklist item | a `work_host_dns` item (`work.<domain>`), and an `edge` field once `WORK_HOST` is set | Uzipsa only: the console and staff host (`dahae workhost`, `dahae edge`). `OpsConsoleParityTest` takes exactly that item out of the Java answer and compares the rest byte for byte |
| `GET /v1/me/export`, `GET /v1/admin/privacy/customers/{id}/export` | booking rows without the intake record | each booking row also has `depositor_name`, `visit_notes`, `contract_snapshot`, `intake_answers` | Uzipsa only: the intake link's consent record and answers belong in the 열람 export (M2.2). `BookingParityTest` takes exactly those fields out of each booking row and compares the rest |
| `GET /v1/admin/pros` | no `kind` | each row has `kind` (`partner`, `crew`, `pool`) | Uzipsa only: DODA crews and the pool row (M1.3). `ConsoleParityTest` takes exactly that field out of each Java row and compares the rest |
| `GET /v1/admin/bookings/{id}` | no `office` | an `office` object (`payment_mode`, `stage`, `depositor_name`, `channel`, `enabled`) | Uzipsa only: office money for phone orders (M2.4), the console's 예약금 · 입금 card. `ConsoleParityTest` takes exactly that key out of the Java body and compares the rest |
| `GET /v1/me/export` and `GET /v1/admin/privacy/customers/{id}/export` | no `leads` section | a `leads` section (the customer's consult requests, matched on the phone) | Uzipsa only: the lead pool (M2.6). `BookingParityTest` takes exactly that section out of the Java answer and compares the rest |
| `Connection: close` on 400, 408, 411, 413, 414, 500, 501, 503 | connection kept | Tomcat closes it | Not configurable in Tomcat; Caddy sits in front, clients keep their own connection (`Target.knownConnectionClose`) |
| Request heads between 64 KiB and ~0.5 MB | accepted | 400 envelope | Tomcat allocates the head buffer per processor; the 512 MB budget gets 64 KiB |
| A live socket reaching the 15 min token lifetime | empty close frame (clients read 1005) | close frame with 1000 | Tomcat cannot send an empty close frame and writes 1005 into the frame, which clients fail as a protocol error; both clients just reconnect (`docs/soak-and-performance.md`) |
| More than 100 requests in progress at once | each runs at once | the rest wait as queued connections | A request in progress holds ~130 KiB of the 208 MiB heap; unbounded, a database outage under load exhausted the heap (`docs/soak-and-performance.md`) |

Values the replay normalises because both servers draw them at random or read them from their own process (not
differences): referral codes, socket tickets, MKK1 bundles and passphrases, `/metrics` values, the pool, disk and
uptime readings of `/v1/admin/ops/status`, new uuids, fresh timestamps, JWTs and file link signatures.

## Running it (this machine)

```sh
RUST_BIN=D:/build/java-p9b/api-rust.exe JAVA_JAR=D:/build/java-p9b/api/libs/api.jar RUST_BACKEND=G:/Uzipsa/backend \
PG=postgres://postgres@127.0.0.1:5434 PREFIX=p9b_replay PSQL=F:/tools/pgsql/bin/psql.exe JAVA=G:/tools/jdk-21/bin/java \
GRADLE="bash D:/build/java-p9b/g.sh" bash parity/replay/run.sh
```

The Rust binary must be built from the commit the Java tree is synced to (`SYNCED_FROM`), and the jar with
`-PrustBackend=<that tree>` so both serve the same spec.
