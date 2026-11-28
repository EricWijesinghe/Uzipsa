#!/usr/bin/env bash
# Memory soak (00-plan.md §9.3) and performance run of one API image under the production container limits
# (deploy/docker-compose.yml: mem_limit 512m, read-only root, 64 MiB /tmp tmpfs, init, pids 256, nofile 65536), on its
# own Docker network with its own Postgres 17. The database is a clone of a template seeded once per WORK dir (Rust
# `api demo load`, 20k payments for the exports, staff, customers signed up through the API), so every image meets the
# same rows. Samples memory every 30 s; with a Java image the GC log is copied out after `docker stop`.
#
#   SEED_IMAGE=<rust image> WORK=<dir> bash run.sh <name> <image> [load.mjs run env: DURATION_S RATE CONC WS ...]
#
# Optional: CPUS (2), BACKUP_EVERY_S (0 = none; a 20 MiB backup-seal + backup-open in a separate container, as install.sh runs it),
# JVM_OPTS (overrides the image's), PG_PAUSE_AT_S + PG_PAUSE_S (freeze Postgres for that long at that point of the
# load: a database outage under load), TEARDOWN=1 (remove Postgres, network and template after this run). Output in $WORK/<name>.*.
set -euo pipefail
export MSYS_NO_PATHCONV=1 # Git Bash: pass /data/... to docker unchanged
here=$(cd "$(dirname "$0")" && { pwd -W 2>/dev/null || pwd; }) # -W: a Windows path for node under Git Bash
name=$1 image=$2
: "${SEED_IMAGE:?SEED_IMAGE=<Rust api image, seeds the template>}" "${WORK:?WORK=<output dir>}"
mkdir -p "$WORK"
export JWT_SECRET=soak-jwt-secret-0123456789abcdef0123456789abcdef
DATA_KEY=00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff
net=soak-$(basename "$WORK")
pg=$net-pg
srv=$net-$name
STAFF_ADMIN=00000000-0000-7000-8000-00000000b001 STAFF_DESK=00000000-0000-7000-8000-00000000b002
export STAFF_ADMIN STAFF_DESK

psql() { docker exec -i "$pg" psql -U postgres -v ON_ERROR_STOP=1 -qAt "$@"; }
api_env=(-e "DATA_KEY=$DATA_KEY" -e "JWT_SECRET=$JWT_SECRET" -e DEV_MODE=1 -e DB_MAX_CONNECTIONS=20 -e RUST_LOG=warn
  -e TRUSTED_PROXY=1 -e PUBLIC_BASE_URL=http://127.0.0.1:8080 -e ALLOWED_ORIGINS=https://app.example.com -e SETUP_CODE=SOAKSETUP1
  -e RATE_LIMIT_AUTH_PER_MIN=1000000 -e RATE_LIMIT_UPLOAD_PER_MIN=1000000 -e RATE_LIMIT_GENERAL_PER_MIN=1000000)

start_api() { # container image db [extra docker args] -> base url
  local c=$1 img=$2 db=$3
  docker run -d --name "$c" --network "$net" --init --read-only --tmpfs /tmp:size=64m --memory 512m --memory-swap 512m \
    --pids-limit 256 --ulimit nofile=65536:65536 --cpus "${CPUS:-2}" -v "$c-up:/data/uploads" -p 127.0.0.1::8080 \
    -e "DATABASE_URL=postgres://postgres@$pg:5432/$db" "${api_env[@]}" "${@:4}" "$img" >/dev/null
  local base="http://$(docker port "$c" 8080 | head -1)"
  for _ in $(seq 1 180); do curl -sf -m 2 "$base/ready" >/dev/null && { echo "$base"; return 0; }; sleep 1; done
  docker logs --tail 30 "$c" >&2; echo "$c never became ready" >&2; return 1
}

# 1. Network, Postgres (production's postgres:17 major) and the template, once per WORK dir.
if ! docker inspect "$pg" >/dev/null 2>&1; then
  rm -f "$WORK/state.json" # a new Postgres has no template
  docker network create "$net" >/dev/null
  # Durability off: on this box the Docker VM disk stalls WAL fsync for minutes, which stalls both servers alike and
  # measures the disk. A database outage is tested on purpose with PG_PAUSE_*.
  docker run -d --name "$pg" --network "$net" --memory 768m -e POSTGRES_HOST_AUTH_METHOD=trust postgres:17-alpine \
    -c fsync=off -c synchronous_commit=off -c full_page_writes=off >/dev/null
  for _ in $(seq 1 60); do docker exec "$pg" pg_isready -U postgres -h 127.0.0.1 >/dev/null 2>&1 && break; sleep 1; done
fi
if [ ! -f "$WORK/state.json" ]; then
  psql -c "DROP DATABASE IF EXISTS tpl WITH (FORCE)" -c "CREATE DATABASE tpl"
  docker run --rm --network "$net" -e "DATABASE_URL=postgres://postgres@$pg:5432/tpl" "${api_env[@]}" -v "$net-seed-up:/data/uploads" \
    "$SEED_IMAGE" api demo load > "$WORK/demo.log" 2>&1
  psql -d tpl <<SQL
INSERT INTO staff (id, email, name, password_hash, role, is_owner) VALUES
  ('$STAFF_ADMIN', 'owner@soak.local', 'Soak Owner', 'x', 'admin', true),
  ('$STAFF_DESK', 'desk@soak.local', 'Soak Desk', 'x', 'consultant', false);
-- A socket opens only while its owner has a live refresh token (a signed-in device).
INSERT INTO refresh_tokens (token_hash, subject, role, expires_at, family_id)
  VALUES (md5(random()::text), '$STAFF_DESK', 'staff_consultant', now() + interval '30 days', gen_random_uuid());
-- demo load numbers its bookings BK<yymm>-00001.. without moving booking_number_seq (the Rust loader does the same),
-- so the first live bookings of the month would collide with them (409 duplicate). Not higher: the number is
-- lpad(nextval, 5), so past 99999 it is cut to 5 digits and every booking collides (both servers; see the doc).
SELECT setval('booking_number_seq', 10000);
INSERT INTO slot_capacity (start_hour, capacity) SELECT h, 100000 FROM generate_series(8, 18) h
  ON CONFLICT (start_hour) DO UPDATE SET capacity = EXCLUDED.capacity;
-- 20k payments over the last year: the ledger/settlement exports stream real volume.
WITH u AS (INSERT INTO users (phone, name) VALUES ('01079990001', 'soak export') RETURNING id),
     b AS (INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount)
           SELECT 'SOAK-1', id, 'studio', '{"road_address":"서울특별시 강남구 테헤란로 1"}'::jsonb, '11680', current_date - 30, 10, 3, 10000, 10000, 0 FROM u RETURNING id)
INSERT INTO payments (booking_id, amount, kind, status, provider, provider_tx_id, idempotency_key, created_at)
  SELECT b.id, 10000 + g, 'full', 'paid', 'fake', 'tx-' || g, 'SOAK-' || g, now() - make_interval(days => g % 360, secs => g % 3600)
    FROM b, generate_series(1, 20000) g;
SQL
  docker rm -f "$net-seed" >/dev/null 2>&1 || true
  base=$(start_api "$net-seed" "$SEED_IMAGE" tpl)
  CONSENT_VERSION=${CONSENT_VERSION:-2026-11-17} node "$here/load.mjs" setup "$base" "$WORK/state.json"
  docker stop -t 10 "$net-seed" >/dev/null && docker rm "$net-seed" >/dev/null
fi

# 2. This run: a clone of the template, the image under the production limits, the load, a sample every 30 s.
db="run_${name//[^a-z0-9]/_}"
psql -c "DROP DATABASE IF EXISTS $db WITH (FORCE)" -c "CREATE DATABASE $db TEMPLATE tpl"
docker rm -f "$srv" >/dev/null 2>&1 || true
docker volume rm "$srv-up" >/dev/null 2>&1 || true
extra=()
if docker run --rm --entrypoint /bin/sh "$image" -c 'test -x /opt/java/bin/java' 2>/dev/null; then
  java=1
  opts=${JVM_OPTS:-$(docker image inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$image" | sed -n 's/^JVM_OPTS=//p')}
  # The GC log goes to the uploads volume (the root FS is read-only; /tmp counts against the cgroup).
  extra=(-e "JVM_OPTS=$opts -Xlog:gc:file=/data/uploads/gc.log:uptime,level,tags:filecount=0")
else java=0; fi
base=$(start_api "$srv" "$image" "$db" "${extra[@]}")
echo "$name: $image at $base (java=$java)"

mem="$WORK/$name.mem.csv"
echo "t,cgroup_current_mib,cgroup_peak_mib,anon_mib,file_mib,proc_rss_mib,proc_hwm_mib,oom_kill" > "$mem"
sample() {
  docker exec "$srv" sh -c '
    for p in /proc/[0-9]*; do case "$(cat $p/comm 2>/dev/null)" in java|api) pid=${p#/proc/};; esac; done
    st=/proc/$pid/status
    rss=$(sed -n "s/^VmRSS:[[:space:]]*\([0-9]*\).*/\1/p" $st); hwm=$(sed -n "s/^VmHWM:[[:space:]]*\([0-9]*\).*/\1/p" $st)
    anon=$(sed -n "s/^anon \([0-9]*\)/\1/p" /sys/fs/cgroup/memory.stat); file=$(sed -n "s/^file \([0-9]*\)/\1/p" /sys/fs/cgroup/memory.stat)
    oom=$(sed -n "s/^oom_kill \([0-9]*\)/\1/p" /sys/fs/cgroup/memory.events)
    echo "$(( $(cat /sys/fs/cgroup/memory.current) >> 20 )),$(( $(cat /sys/fs/cgroup/memory.peak) >> 20 )),$((anon >> 20)),$((file >> 20)),$((rss >> 10)),$((hwm >> 10)),$oom"'
}
t0=$(date +%s)
( while docker inspect -f '{{.State.Running}}' "$srv" 2>/dev/null | grep -q true; do
    echo "$(( $(date +%s) - t0 )),$(sample 2>/dev/null || echo ',,,,,,')" >> "$mem"; sleep 30; done ) &
sampler=$!
pause=
if [ -n "${PG_PAUSE_AT_S:-}" ]; then
  ( sleep "$PG_PAUSE_AT_S"; docker pause "$pg" >/dev/null; echo "postgres paused at $(( $(date +%s) - t0 ))s" >> "$WORK/$name.pause.log"
    sleep "${PG_PAUSE_S:-60}"; docker unpause "$pg" >/dev/null; echo "postgres resumed at $(( $(date +%s) - t0 ))s" >> "$WORK/$name.pause.log" ) &
  pause=$!
fi
backup=
if [ "${BACKUP_EVERY_S:-0}" -gt 0 ]; then
  # As install.sh's api_backup does it: `docker compose run` of the same image, its own 512 MB container, image JVM flags.
  ( while sleep "$BACKUP_EVERY_S"; do
      docker run --rm --network "$net" --read-only --tmpfs /tmp:size=64m --memory 512m --memory-swap 512m -v "$srv-up:/data/uploads" \
        -e TMPDIR=/data/uploads -e "DATABASE_URL=postgres://postgres@$pg:5432/$db" "${api_env[@]}" "$image" sh -c \
        'cd /data/uploads && head -c 20971520 /dev/urandom > bk.in && api backup-seal bk.in bk.sealed && api backup-open bk.sealed bk.out && cmp bk.in bk.out && rm -f bk.in bk.sealed bk.out && echo backup ok' \
        >> "$WORK/$name.backup.log" 2>&1 || echo "backup FAILED at $(( $(date +%s) - t0 ))s" >> "$WORK/$name.backup.log"
    done ) &
  backup=$!
fi
rm -f "$WORK/$name.timeline.jsonl"
node "$here/load.mjs" run "$base" "$WORK/state.json" "$WORK/$name" | tee "$WORK/$name.load.log"
[ -n "$backup" ] && kill "$backup" 2>/dev/null || true

# 3. docker stop as the deploy does it (10 s grace): exit code and time, then the GC log.
s0=$(date +%s%N)
docker stop -t 10 "$srv" >/dev/null
stop_ms=$(( ($(date +%s%N) - s0) / 1000000 ))
exit_code=$(docker inspect -f '{{.State.ExitCode}}' "$srv")
oom=$(docker inspect -f '{{.State.OOMKilled}}' "$srv")
wait "$sampler" 2>/dev/null || true
echo "{\"stop_ms\":$stop_ms,\"exit_code\":$exit_code,\"oom_killed\":$oom}" | tee "$WORK/$name.stop.json"
docker logs "$srv" > "$WORK/$name.server.log" 2>&1
if [ "$java" = 1 ]; then docker cp "$srv:/data/uploads/gc.log" "$WORK/$name.gc.log" >/dev/null && python "$here/gc_summary.py" "$WORK/$name.gc.log" | tee "$WORK/$name.gc.json"; fi
docker rm "$srv" >/dev/null && docker volume rm "$srv-up" >/dev/null
psql -c "DROP DATABASE IF EXISTS $db WITH (FORCE)"
if [ -n "${TEARDOWN:-}" ]; then
  docker rm -f "$pg" >/dev/null; docker network rm "$net" >/dev/null; docker volume rm "$net-seed-up" >/dev/null 2>&1 || true
fi
