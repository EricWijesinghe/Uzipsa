# Memory soak and performance (phase 9)

What was measured for 00-plan.md §9.3 (memory gate), §12 items 5 and 7 (docker stop, soak), and the performance check
against the Rust server on the same box. Measured 2026-11-28 on the `port` branch (d7e1828d plus the fixes below)
against the Rust image of Uzipsa master ab44b22a. The harness is `parity/soak/`. The raw outputs are not in the repository.
The latest check of the master image comes first, then the re-run of 2026-11-29 that replaced ParallelGC with G1. The
sections after them are the 2026-11-28 measurements they refer to.

## Master image 85c8cec2, 2026-11-29: §9.3 passes again

Image: Uzipsa master 85c8cec2 (`docker/Dockerfile` as committed: G1, `MaxGCPauseMillis=50`, `G1ReservePercent=20`,
`-Xms208m -Xmx208m`, no flag overrides), built from `git archive` of that commit. It has every server fix of `port`
(fc0e2821, 0441c0c6, a3ea180b, 106afcab, a005dece, 85c8cec2) and Tomcat 11.0.29. On amd64 its runtime is the same as
master 1c3da7b4: the later commits change tests, docs, the image label and the build stages (Gradle retries, jlink in
its own stage, the `21-jdk-noble` tag), not the server code or `JVM_OPTS`, and the tag's linux/amd64 manifest is the
one measured (`sha256:02414d70…`, Temurin 21.0.13.1_2). The template was seeded by a Rust image of master from before f9b58f11
(no migration changed since). Same load as below: 200 customers, 1,000 sockets, 50 req/s, a CSV export every minute,
a backup round trip every 30 minutes in its own container; production limits (512 MB, read-only root, `--init`,
64 MiB `/tmp`, pids 256). The two runs overlapped for their first hour, each with its own network and Postgres, on the
shared Docker Desktop VM.

| Run | Requests | Errors | p50 / p95 / p99 ms | RSS max (at 15 min → end) | cgroup peak | OOM | GC p99 / max ms after warm-up | Full GCs | `docker stop` |
|---|---:|---:|---|---|---:|---:|---|---:|---|
| **2 CPUs, 2 h (the §9.3 soak)** | 360,119 | 0 | 16.9 / 26.2 / 36.4 | 419 (417 → 419) | 415 | 0 | 5.9 / 10.2 (all: 38) | 0 | 0.8 s, exit 0 |
| **1 vCPU, 1 h** | 180,059 | 0 | 16.8 / 24.7 / 31.4 | 421 (420 → 421) | 410 | 0 | 10.7 / 16.8 (all: 107) | 0 | 1.1 s, exit 0 |

- **§9.3 passes**: no OOM kill, RSS ≤ 450 MiB, p99 GC pause ≤ 100 ms. No full GC and no evacuation failure in either
  run, GC at 0.14 % (2 CPUs) and 0.26 % (1 vCPU) of the time. RSS grew 2 MiB in the last 105 minutes on 2 CPUs and
  1 MiB in the last 45 on 1 vCPU, so the JVM flags are unchanged. The only pauses over 100 ms were on 1 vCPU at 7 s
  and 14 s of uptime (102 and 107 ms, before the load), as in the run below.
- Exports: 119 and 59, none failed, p99 93 / 228 ms. Backups: 3 of 3 and 2 of 2 `backup ok`. No non-2xx answer.
- Sockets: 1,000 open at the end of both runs, all closed and reopened at each 15-minute token lifetime (2 h: 8,000
  opens, 14.1 M events). No 1008 any more. Instead 32 (2 CPUs) and 471 (1 vCPU) of the first 1,000 upgrades closed
  with 1006 in the first minute and opened 5 s later. Cause: the harness. `load.mjs` sent each request with its own
  `X-Forwarded-For` (production is behind Caddy with `TRUSTED_PROXY=1`), but not the socket upgrades. So all 1,000
  upgrades came from the Docker gateway's address, and 0441c0c6's cap of 24 requests in progress per address refused
  part of the burst with 429 (a refused upgrade is a 1006 for the client). `load.mjs` now sends the header on the
  upgrade too. A 3-minute 1-vCPU check with it opened all 1,000 sockets at the first attempt, no close.
- 1 vCPU: the first minute had p99 395 ms and a 1.6 s maximum while the 1,000 sockets connected. After that, the worst
  minute p99 was 36 ms on 1 vCPU and 51 ms on 2 CPUs.

## Re-run 2026-11-29: clean 2 h soak, 1 vCPU, and the switch to G1

Image: `port` 034a631b plus the startup fix of a87b4edf, built against the `backend/` of Uzipsa master 4ba2813f. It
does not have fc0e2821, 0441c0c6 and a3ea180b (request-thread waits, slow-client limits, step-up epochs), which landed
on `port` during the runs. The Rust image of 4ba2813f seeded the template. The load is the same as below: 200
customers, 1,000 sockets, 50 req/s, a CSV export every minute and a backup round trip every 30 minutes in its own container. Each run had its own
network and Postgres. The 2 h and 1 h runs overlapped (at most three at once), and an installer e2e and other jobs ran
on the same Docker Desktop VM (24 CPUs, 12 GB).

| Run | Requests | p50 / p95 / p99 ms | RSS max (after 15 min) | cgroup peak | OOM | GC p99 / max ms | Full GCs > 100 ms after warm-up | `docker stop` |
|---|---:|---|---|---:|---:|---|---|---|
| ParallelGC, 2 CPUs, 2 h | 360,113 | 16.7 / 26.2 / 48.0 | 422 (407–422) | 430 | 0 | 11.1 / 421 | 10, 120–421 ms, every 5–7 min | 1.1 s, exit 0 |
| ParallelGC, 1 vCPU, 1 h | 180,059 | 14.7 / 24.6 / 31.5 | 424 (421–424) | 417 | 0 | 52.9 / 577 | 7, 107–577 ms | 2.0 s, exit 0 |
| G1, 2 CPUs, 45 min, `G1ReservePercent` 10 (no backups) | 135,044 | 14.7 / 24.8 / 29.3 | 416 (410–416) | 406 | 0 | 12.2 / 145 | 1, 145 ms: an evacuation failure when the sockets expired together | 1.1 s, exit 0 |
| **G1, 1 vCPU, 1 h** | 180,059 | 16.8 / 26.0 / 38.0 | 423 (405–423) | 430 | 0 | 25.0 / 103 | **0** (steady max 47 ms; the 103 ms is at 9 s of uptime) | 1.2 s, exit 0 |
| **G1, 2 CPUs, 2 h (the §9.3 soak)** | 360,119 | 15.7 / 26.3 / 38.9 | 418 (399–418) | 417 | 0 | 10.8 / 47 | **0**, and no full GC at all | 1.7 s, exit 0 |

The G1 runs used `-XX:+UseG1GC -XX:MaxGCPauseMillis=50 -XX:G1ReservePercent=20`, except where the table says 10. All
other flags were the image's. **§9.3 passes with both collectors**: no OOM kill, RSS ≤ 450 MiB, and p99 GC pause
≤ 100 ms. The image now uses G1 (`docker/Dockerfile`), because:

- ParallelGC's full GCs came back. The old generation fills about every 6 minutes, and each full GC of the ~100 MiB live
  heap took 120–580 ms. The 32-minute run of 2026-11-28 measured 38–81 ms for the same collections. The difference
  was not isolated: the host was busy, and a stop-the-world collection under a 2-CPU quota is sensitive to that. On
  1 vCPU it was the same.
- G1 collects the old generation concurrently. It had no full GC in 2 hours on 2 CPUs and no full GC in 1 hour on
  1 vCPU. The longest pause after warm-up was 47 ms, with GC at 0.17–0.3 % of the time. RSS was the same or lower:
  418 / 423 MiB against ParallelGC's 422 / 424 MiB.
- `G1ReservePercent=20`: at the default of 10, the burst of 1,000 sessions expiring and reconnecting at once caused one
  evacuation failure and a 145 ms full GC in 45 minutes. At 20 there were none in 3 hours of runs.

What else the runs showed:

- Errors: there were none outside about one minute at 02:39, when the Docker VM stalled. All three runs going at that moment
  lost the same minute: ParallelGC 2 h 675 errors, G1 1 vCPU 652, G1 2 h 672 (client timeouts of up to 22 s, and on
  ParallelGC 40 × `500` for `Failed to obtain JDBC Connection`). Each run was back to normal within the next minute.
  G1 2 h also had one failed request at minute 8.
- Sockets: 1,000 open at the end of every run. The server closed all of them at each 15-minute token lifetime and they
  reopened (2 h: 8,000 opens, 13.1–13.6 M events delivered). On 1 vCPU, 36 (ParallelGC) and 53 (G1) of the 1,000
  sockets closed with 1008 in the first seconds. All 1,000 connect within about 4 s, each session check needs one of the
  20 pool connections, and on one CPU some waited past the pool timeout. A failed check ends the session, as in Rust.
  The apps reopened them 5 s later.
- Exports: 119 in each 2 h run, none failed. p50 51 / 63 ms, p99 120 / 224 ms (ParallelGC / G1). Backups: 3 of 3
  `backup ok` in each 2 h run and 2 of 2 in each 1 h run.
- Harness fix (133bc250): owner step-ups have been single-use since the `stepup_burned` migration, and `load.mjs`
  forged them without a `jti`. So every CSV export got `403`, and a first 1 h ParallelGC run and a first 2 h attempt
  (stopped at 65 minutes) streamed no exports. They are not in the table. Their memory and GC matched the runs above.
- An earlier attempt the same night was lost when Docker Desktop stopped responding (memory pressure on the host). It is
  not counted.

## Result (2026-11-28)

| Gate | Result |
|---|---|
| Memory soak, 2 h, 512 MB cap (§9.3: no OOM kill, RSS ≤ 450 MB, p99 GC pause ≤ 100 ms) | **Pass.** 2 h at 50 req/s with 1,000 sockets: no OOM kill, RSS at most 432 MiB (426–432 after warm-up, no upward trend), p99 GC pause 12 ms |
| `docker stop` / SIGTERM | exit 0 in every run except the heap-exhausted one before fix 2 (13 Java and 9 Rust `docker stop -t 10`, 0.5–2.4 s, the 2 h soak's 0.9 s; StopDrainTest 4.6 s with a held request and a held job). The JVM's default 143 was already replaced in phase 9 (`Main`), so nothing needed fixing here |
| No full GC over 100 ms under normal load | **Met with ParallelGC** in this run; not in the longer runs of 2026-11-29, so the image now uses G1 (first section). A 32-minute run at the soak load, covering two socket-expiry rounds, had no pause over 100 ms (max 85 ms at startup, 81 ms after warm-up), young-GC p50 1.7 ms and the same RSS (max 426 MiB). With §9.1's SerialGC (the 2 h soak), every socket-expiry round forced a full GC of 101–152 ms. |
| Performance vs Rust | At the same 50 req/s load, Java's p50/p95/p99 are the same as Rust's or lower (table below). With 32 workers back to back on 2 CPUs, Java did 1.9× Rust's throughput at a lower p95/p99. Java uses about 2× the memory (RSS 380 MiB against 180 MiB) |

Four problems turned up under load and are fixed in this commit. The first two would have taken a production server
down. Two latent bugs that Rust shares are listed after the JVM flags.

1. **HTTP stopped once about 1,000 apps were online.** `server.tomcat.max-connections` was 1000, and an upgraded
   WebSocket keeps counting against that cap. With the soak's 1,000 idle sockets, new HTTP connections waited in the
   accept queue. From the second minute on, a third of all requests timed out at 60 s, and the Docker health check went
   `unhealthy`. The cap is now 4096 (`application.properties`, with the memory reasoning there). Rust has no cap.
2. **A database outage filled the heap, and the server never recovered.** Each request ran on its own virtual thread,
   so nothing limited how many requests were in progress. Each one holds a Tomcat processor: the 64 KiB head buffer plus
   the request and response objects, about 130 KiB of heap. A 60 s `docker pause` of Postgres under the soak load piled
   up about 1,000 of them. The 208 MiB heap filled up, and the JVM then ran nothing but back-to-back full GCs: 3,287 of
   them, about 110 ms each, for the remaining 5 minutes. No request got an answer after the database came back.
   `docker stop` ended in SIGKILL (exit 137). Requests now run on a pool of 100 platform threads
   (`spring.threads.virtual.enabled=false`, `server.tomcat.threads.max=100`). Requests past the pool wait as queued
   connections, which cost little memory. Background loops and socket pumps still start their own virtual threads.
   Same test after the fix: answers were back to normal (p99 25 ms) within a minute of the database coming back, there
   were no OutOfMemoryErrors, and the server exited 0. Rust recovers in about the same time (table below).
3. **Each socket kept 24 KiB of inbound buffers it never used.** The socket reads inbound messages through Partial
   handlers and ignores their content, so Tomcat's 8 KiB binary + 8 Ki-char text buffers per socket were wasted. They
   are now 1 KiB each (servlet context parameters `org.apache.tomcat.websocket.textBufferSize` and `binaryBufferSize`).
   At 1,000 sockets the live heap went from about 125 MiB to 95 MiB, and RSS from 382 MiB to 353 MiB. The new contract
   test `RealtimeSocketTest.longInboundMessagesAreIgnoredAndTheSocketStaysOpen` sends 100 kB text and binary messages
   and checks that the socket still delivers events. It passes on both servers.
4. **Wrong close frame at the 15-minute token lifetime.** Rust closes the socket with an empty close frame, which
   clients report as 1005. Tomcat cannot send an empty close frame: when asked for 1005, it writes 1005 into the frame.
   RFC 6455 forbids that, and clients fail the connection as a protocol error (1006). Java now sends 1000. Measured with
   20 sockets for 16 minutes: Rust 20 × 1005, Java before the fix 20 × 1006, after the fix 20 × 1000. The Flutter client
   treats every close the same way (it reconnects), so users see no difference. The difference is listed in
   `parity/replay/README.md`.

JVM flags (`docker/Dockerfile`) as of 2026-11-28: three changes; the other §9.1 flags are unchanged. (ParallelGC was replaced
by G1 on 2026-11-29; see the first section.)
- `-XX:+UseParallelGC` (was `-XX:+UseSerialGC`). The RSS is the same, but its full GCs stay under 100 ms. On one CPU it
  runs one GC thread, which is what SerialGC does.
- `-Xms208m` (was 128m). The heap fills within minutes anyway, and growing it caused promotion-failure full GCs during
  warm-up.
- `-XX:SweeperThreshold=50` (JDK default 15). Compiled code is unloaded only in a full GC. With the default, every 7 MiB
  of new JIT code (15% of the 48 MiB code cache) forced one, at 75–110 ms with 1,000 sockets.

2026-12-03: `-Xms208m -Xmx208m` became `-XX:InitialRAMPercentage=40.625 -XX:MaxRAMPercentage=40.625`. Under the 512 MB
`mem_limit` that is the same 208 MiB heap; a raised limit raises the heap with it (1 GB: 416 MiB). The rest of the
budget (metaspace 128 MiB, code cache 48 MiB, direct 32 MiB, thread stacks) is fixed, so a limit below 512 MB leaves
less heap than the soak measured; keep 512 MB as the floor. Without any memory limit the JVM takes the percentage of
the host's RAM, so the image always runs with one (compose, StopDrainTest and the soak set 512m).

Also found, not changed, because Rust has the same code and the fix belongs there first (the Java port copies it):
- **Booking numbers run out at 99,999.** The number is `'BK' || yymm || '-' || lpad(nextval('booking_number_seq'), 5,
  '0')` (`booking_core.rs`, `BookingCore.java`). The sequence is never reset, and `lpad` cuts a 6-digit value to 5
  characters. So from the 100,000th booking of an install, every new booking repeats an earlier number and fails with
  `409 duplicate`. The soak hit this: the harness had moved the sequence to 90,000, and after about 10,000 bookings
  every booking request failed (8,962 times, all in the last 40 minutes). The harness now starts the sequence at 10,000.
- **Demo bookings collide with real ones.** `api demo load` numbers its bookings `BK<yymm>-00001…` without moving the
  sequence. So on a demo install, the first real bookings of the month fail with `409 duplicate` until the sequence
  passes the demo numbers.

## Setup

- Box: Windows 11, 24 logical CPUs, 32 GB. Docker Desktop (WSL 2) runs the containers. The Node load generator runs on
  the host and goes through Docker's port proxy, the same for both servers.
- Server container, as in `deploy/docker-compose.yml`: `--memory 512m --memory-swap 512m`, read-only root, 64 MiB
  `/tmp` tmpfs, `--init`, `--pids-limit 256`, nofile 65536, plus `--cpus 2` (a small VPS). Env: `DB_MAX_CONNECTIONS=20`,
  `TRUSTED_PROXY=1` (every request carries an `X-Forwarded-For` from a pool of 2,000 client addresses, the webhooks from
  8 Toss addresses), `DEV_MODE=1` (fake SMS, payment and push providers; needed for OTP sign-up and the unsigned webhooks).
- Postgres 17 (alpine) in its own container on the same Docker network, `--memory 768m`, with `fsync=off`,
  `synchronous_commit=off` and `full_page_writes=off`. Reason: in the first soak attempt, the Docker VM's disk stalled
  WAL flushes for 2–3 minutes at a time (LWLock:WALWrite / IO:WalSync in `pg_stat_activity`). The same stalls hit the
  Rust run (one 3-minute window with a p99 of 7.8 s). They measure the disk, not the server. A database outage is now
  tested on purpose with `docker pause` (below).
- Data: the template database is made once per run directory. Rust's `api demo load` creates it, then 20,000 payments
  over the last year are added (so the exports stream real volume), plus staff and 200 customers who sign up through the
  API (OTP, consents, an address, a chat thread). Every server gets its own clone of the template.
- Load (`load.mjs`), mixed by weight:

| Class | Share | Requests |
|---|---:|---|
| public read | 34% | `/health`, `/v1/config`, `/v1/services`, `/v1/public/reviews`, `/v1/public/offers`, `/c/studio/11680`, `/v1/slots?date=` |
| customer read | 24% | `/v1/me`, `/v1/bookings`, `/v1/chat/threads`, `/v1/me/notifications`, `/v1/me/points`, `/v1/me/addresses` |
| chat | 12% | customer message to their thread, then 30% a staff reply, else a re-read of the thread (fans out to the sockets) |
| booking (consult-first) | 10% | request (`POST /v1/bookings`, status 0) → for half of them the desk prices it (`send-quote`, holds the seat) → the customer reads it and cancels |
| staff read | 8% | `/v1/admin/bookings`, `/v1/admin/dashboard`, `/v1/admin/threads` (with step-up) |
| webhook | 6% | `POST /v1/webhooks/tosspayments` (PAYMENT_STATUS_CHANGED for an unknown order) and `POST /v1/webhooks/toss` (payout kick) |
| socket ticket | 6% | `POST /v1/realtime/ticket` |
| CSV export | 1 a minute | owner's 365-day ledger (70%) or settlement export, streamed to the end |

  Plus 1,000 idle WebSockets: 900 customers and 100 desk sockets, each with its own ticket. A dropped socket is reopened
  after 5 s. Plus, in the soak, a 20 MiB `backup-seal` + `backup-open` + compare every 30 minutes, in a separate
  container of the same image (512 MB, the image's JVM flags), the way `install.sh` runs `api_backup`.
- Measured: the server's latency per class; every non-2xx status by route; cgroup `memory.current`/`memory.peak`, the
  process VmRSS/VmHWM and `memory.events` oom_kill every 30 s; the JVM GC log (`-Xlog:gc`, written to the uploads
  volume); and `docker stop -t 10` (time and exit code).

## Soak: 2 hours, Java image, 512 MB cap

Image: the build of this commit with two differences: no fix 4 (the close code, one line), and SerialGC instead of
ParallelGC (the switch came after this run, see GC). Load: 50 req/s for 7,200 s, 1,000
sockets, a CSV export every minute, and a backup round trip every 30 minutes in its own container.

| | |
|---|---|
| Requests | 360,119 (50.0/s); p50 10.5, p95 23.4, p99 37.5, max 2,274 ms |
| Non-2xx | 8,962 × `POST /v1/bookings 409 duplicate`, all from minute 82 on: the booking-number bug above, set off by the harness. Every other request got a 2xx |
| Sockets | 1,000 open at the end. The server closed all of them at each 15-minute token lifetime, and all reopened: 8,000 opens in total, 12.0 M events delivered |
| Exports | 119, 0 errors; p50 65 ms, p99 251 ms |
| Backups | 4 in separate containers (minutes 30, 60, 90, 120), all `backup ok` |
| Process RSS | 272 MiB at start, 426 MiB at minute 15, then 426–432 MiB to the end (max 432) |
| cgroup memory.current | 414–424 MiB after warm-up. `memory.peak` 482 MiB at minute 11: a leftover backup loop from the first attempt ran one `backup-seal` + `backup-open` (`-Xmx128m`) inside the server's own cgroup. That is worse than production, and there was no OOM kill |
| oom_kill | 0 |
| Live heap after young GCs | 94–110 MiB, sampled every ~10 minutes over the 2 h. It does not grow |
| GC | 4,415 young GCs (p50 3.7, p99 11.2, max 185 ms) and 12 full GCs; p99 over all pauses 12.4 ms; GC took 0.29% of the time |
| `docker stop` at the end | 0.9 s, exit 0 |

The 12 full GCs:
- 3 at startup (Metadata GC Threshold, 15–80 ms).
- 2 in warm-up (CodeCache GC Threshold, 128 ms at 25 s and 102 ms at 159 s).
- 7 at the socket expiries (allocation failure every 905 s, 101–152 ms). All 1,000 sockets were opened in the same
  4 seconds, so they also expire together. The 1,000 dead sessions are in the old generation when the 1,000 new ones
  arrive. One of the 7 took 840 ms, at minute 30, when the backup container ran at the same moment (CPU contention
  under `--cpus 2`).

Ops alert seen: `background jobs stalled jobs=[payout_sync]` every 5 minutes from minute 65 on. This comes from
`DEV_MODE`: neither server starts the payout sync in dev mode, and `jobs.rs::stalled` counts from process start, so
Rust raises it after an hour as well.

## Performance: Rust vs Java on the same box

Both images ran under the same limits (512 MB, 2 CPUs) against the same template, with the same load generator. The
Java image is the soak's build (SerialGC). The
2-hour Java soak ran at the same time on its own network and Postgres, for all four runs alike. Latencies are in ms and
were measured at the client.

**Open loop, 50 req/s for 10 minutes, 1,000 sockets** (the §9.3 load):

| | requests | errors | p50 | p95 | p99 | max | RSS end (MiB) | cgroup peak (MiB) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Rust | 30,009 | 0 | 10.2 | 31.9 | 41.8 | 67 | 180 | 176 |
| Java | 30,009 | 0 | 10.5 | 21.5 | 27.0 | 166 | 379 | 374 |

| p50 / p99 per class | booking | chat | customer read | public read | staff read | webhook | ticket | CSV export |
|---|---|---|---|---|---|---|---|---|
| Rust | 31.3 / 52.0 | 18.2 / 35.0 | 8.7 / 21.4 | 9.1 / 21.6 | 13.4 / 28.8 | 7.8 / 19.7 | 8.7 / 21.5 | 8.6 / 56.8 |
| Java | 16.7 / 31.7 | 14.2 / 27.9 | 9.9 / 22.0 | 9.7 / 22.1 | 14.3 / 29.6 | 9.5 / 20.8 | 9.7 / 21.9 | 59.7 / 80.1 |

**Closed loop, 32 workers back to back for 5 minutes, 1,000 sockets** (saturation on 2 CPUs):

| | throughput (req/s) | requests | errors (all 429 webhook limit) | p50 | p95 | p99 | max | RSS end (MiB) | cgroup peak (MiB) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Rust | 362 | 108,683 | 2,144 | 27.3 | 358 | 626 | 2,192 | 173 | 198 |
| Java | 702 | 210,536 | 7,948 | 29.4 | 102 | 171 | 914 | 421 | 449 |

The only non-2xx answers were the expected `429 rate_limited` on the webhooks (120 a minute per address, 8 addresses).
Under saturation, Rust's bookings and chat writes queue the most (booking p50 337 ms against Java's 81 ms). Java's
steady-state GC under saturation took 7% of the time, with two full GCs of 123 and 135 ms (allocation failure).

Run-to-run spread on this box is large. Earlier runs of the same load, with Postgres durability still on and before
fixes 2–4: Rust 50 req/s p99 65 ms and 42 ms (and 7.8 s in the run hit by a disk stall); Rust closed loop 495 and
488 req/s; Java closed loop 658 req/s. So Java ≥ Rust on latency at 50 req/s, and Java ≥ 1.3× Rust's throughput, hold in
every run. The 1.9× above is the best case for Java.

**Database outage: Postgres frozen (`docker pause`) for 60 s at minute 2.5, 50 req/s, 1,000 sockets, 8 minutes:**

| | requests answered | non-2xx during the outage | client timeouts (60 s) | normal again | `docker stop` |
|---|---:|---:|---:|---|---|
| Rust | 23,555 | 2,135 × 500 (after its 10–15 s wait for a connection) | 0 | within 1 min of resume | 0.9 s, exit 0 |
| Java, before fix 2 | 11,512 | 1,361 | 2,608 | never (heap full, full GC every ~110 ms) | 10.6 s, **exit 137** |
| Java, after fix 2 | 21,954 | 449 × 500 | 9 | within 1 min of resume | 0.9 s, exit 0 |

On both servers every socket closed with 1008 during the outage: the session re-check counts a failed lookup as a
session that ended. Every socket reopened afterwards. During the outage, Java queues the requests past its 100 threads,
while Rust fails each one after its connection wait. So Java has fewer 500s, and a few requests waited past the
client's timeout.

## GC

All runs used `-Xms208m -XX:SweeperThreshold=50`. All used SerialGC except the last row.

| Run | young GCs (p50 / p99 / max) | full GCs | full GCs over 100 ms |
|---|---|---|---|
| 50 req/s, 10 min | 301 (4.2 / 34 / –) | 5: 3 at startup (Metadata GC Threshold, the third 104 ms at 7 s), 2 code cache (96 ms at 29 s, 97 ms at 187 s) | 1, at startup |
| Closed loop, 5 min (saturation) | 2,438 | 8 | 5 (code cache during warm-up 110–201 ms; allocation failure 123 and 135 ms) |
| Soak, 2 h | 4,415 (3.7 / 11.2 / 185) | 12: 3 at startup, 2 code cache in warm-up (128, 102 ms), 7 at the socket expiries (one every 905 s) | 9: the 2 in warm-up and the 7 at the expiries (101–152 ms, one 840 ms with the backup container running alongside) |
| ParallelGC, 32 min, soak load | 903 (1.7 / – / –; p99 over all pauses 10.7) | 9: 2 Metadata, 3 code cache (67–85 ms), 4 Ergonomics (38–81 ms, two of them at the expiries) | 0 |

A full GC costs about 1 ms per MiB of live heap here, and the live heap with 1,000 sockets is about 95–110 MiB. So a
full GC stays near 100 ms whatever triggers it. Under SerialGC, a full GC came every 15 minutes, because the socket
expiries left 1,000 dead sessions in the old generation each time. ParallelGC's two threads do the same work in 40–80 ms.
The 2 h soak ran SerialGC; ParallelGC was measured for 32 minutes (memory the same: RSS 412–426 MiB, cgroup peak
413 MiB). A longer ParallelGC soak, and a run on one vCPU, where both collectors are single-threaded, are still open.
`-XX:MetaspaceSize=96m` would remove the startup Metadata GC Threshold collections; it was not measured here.

### Re-sync 2 image (ParallelGC, streamed uploads), 88 minutes, not a clean run

The committed image (uzipsa-api-java built from bf9b074c's tree, the Dockerfile as committed) ran the soak load above
(200 customers, 1,000 sockets, 50 req/s, exports every 60 s, backups every 30 min) for 88 minutes. The run was cut short
when its output directory was removed by an unrelated cleanup, so only the end state and the GC log survive. The host
was busy throughout: contract suites, replays, image builds and other jobs ran beside it.

- Memory: Java process VmHWM 432 MiB, RSS 418 MiB at the end; cgroup memory.peak 420 MiB; no OOM kill, no restart, no
  OutOfMemoryError in the log. Same as the 2 h SerialGC soak.
- GC (2,710 pauses after warm-up, ParallelGC): young p50 2.4 ms, p99 over all pauses 58 ms, GC time 0.34 %. 16 full GCs
  (Ergonomics); 10 of them over 100 ms (100-583 ms, one 1,043 ms) where the 32-minute ParallelGC run had none.

The pause regression is not explained yet: CPU contention from the other jobs (the container has 2 CPUs, the host was
loaded) is the likely cause, but it has not been ruled out. The 2 h and 1-vCPU runs of 2026-11-29 (first section) showed
the same long full GCs with ParallelGC, and the image moved to G1.

## Reproduce

```sh
# Docker, Node 22+, python; SEED_IMAGE = the Rust image of the commit the Java tree is synced to
SEED_IMAGE=<rust image> WORK=<dir> CUSTOMERS=200 WS=1000 DURATION_S=7200 RATE=50 EXPORT_EVERY_S=60 BACKUP_EVERY_S=1800 \
  bash parity/soak/run.sh java-soak <java image>
SEED_IMAGE=<rust image> WORK=<dir> DURATION_S=600 RATE=50 bash parity/soak/run.sh rust-50rps <rust image>   # then java-50rps <java image>
SEED_IMAGE=<rust image> WORK=<dir> DURATION_S=300 CONC=32 bash parity/soak/run.sh java-c32 <java image>
SEED_IMAGE=<rust image> WORK=<dir> CPUS=1 CUSTOMERS=200 WS=1000 DURATION_S=3600 RATE=50 EXPORT_EVERY_S=60 BACKUP_EVERY_S=1800 \
  bash parity/soak/run.sh java-1cpu <java image>   # one vCPU
SEED_IMAGE=<rust image> WORK=<dir> DURATION_S=480 RATE=50 PG_PAUSE_AT_S=150 PG_PAUSE_S=60 bash parity/soak/run.sh java-stall <java image>
```

Each run writes `<name>.summary.json` (latency per class, every non-2xx by route, sockets),
`<name>.timeline.jsonl` (one line a minute), `<name>.mem.csv`, `<name>.stop.json`, and for Java `<name>.gc.log` with
`<name>.gc.json` (`gc_summary.py`). Runs in one `WORK` share the template and its Postgres. `TEARDOWN=1` on the last run
removes them.
