#!/usr/bin/env bash
# Differential replay: Rust and Java side by side, each on its own clone of one seeded template database, then
# contract/ReplayTest replays the corpus against both and writes the report.
#
#   RUST_BIN=<api binary> JAVA_JAR=<api.jar> PG=postgres://postgres@127.0.0.1:5434 PREFIX=p9b_replay \
#     RUST_BACKEND=<Rust backend dir> bash parity/replay/run.sh [report.md]
#
# Needs psql on PATH (or PSQL=...), java on PATH (or JAVA=...), and the gradle command in GRADLE (default ./gradlew).
# Optional: GRADLE_ARGS (more gradle arguments), WORK (logs and upload dirs), RUST_PORT / JAVA_PORT (28481 / 28480),
# SETTLE_SECS (template job settle time, 10), KEEP_DBS=1 (leave the databases for a look after a diff).
# The template is rebuilt each run: `api demo load` (migrations, first-run seed, demo rows), one Rust start so the startup
# job passes settle, then the replay staff (owner, admin, consultant). Clones and the template are dropped at the end;
# servers are stopped by PID.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
report=${1:-$root/parity/replay/report.md}
: "${RUST_BIN:?RUST_BIN=<Rust api binary>}" "${JAVA_JAR:?JAVA_JAR=<api.jar>}" "${RUST_BACKEND:?RUST_BACKEND=<Rust backend dir>}"
PG=${PG:-postgres://postgres@127.0.0.1:5434}
PREFIX=${PREFIX:-replay}
PSQL=${PSQL:-psql}
JAVA=${JAVA:-java}
GRADLE=${GRADLE:-./gradlew}
RUST_PORT=${RUST_PORT:-28481}
JAVA_PORT=${JAVA_PORT:-28480}
work=${WORK:-$(mktemp -d)}
mkdir -p "$work"

sql() { "$PSQL" "$PG/postgres" -v ON_ERROR_STOP=1 -qAtc "$1"; }
export JWT_SECRET=replay-jwt-secret-0123456789abcdef0123456789
export DATA_KEY=00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff
export PUBLIC_BASE_URL=http://127.0.0.1:18090 ALLOWED_ORIGINS=https://app.example.com
export RATE_LIMIT_AUTH_PER_MIN=100000 RATE_LIMIT_UPLOAD_PER_MIN=100000 RATE_LIMIT_GENERAL_PER_MIN=100000 UPLOAD_DAILY_QUOTA=100000
export DB_MAX_CONNECTIONS=10 RUST_LOG=${RUST_LOG:-warn} SETUP_CODE=REPLAYSETUP1 SETUP_CODE_AT=$(date +%s)
# App links (/.well-known/*) answer only with these set.
export ANDROID_CERT_SHA256=$(printf "AB:%.0s" $(seq 31))AB APPLE_TEAM_ID=ABCDE12345
pids=()
cleanup() {
  for p in "${pids[@]}"; do kill "$p" 2>/dev/null || true; done
  sleep 2
  [ -n "${KEEP_DBS:-}" ] && return # KEEP_DBS=1: leave the clones for a look after a diff
  for db in "${PREFIX}_rs" "${PREFIX}_java" "${PREFIX}_tpl"; do sql "DROP DATABASE IF EXISTS $db WITH (FORCE)" || true; done
}
trap cleanup EXIT

wait_ready() {
  for _ in $(seq 1 120); do curl -sf "http://127.0.0.1:$1/ready" >/dev/null && return 0; sleep 1; done
  echo "server on :$1 never became ready" >&2; return 1
}

serve() { # name port db -> pid in $!
  local name=$1 port=$2 db=$3
  # Someone else's server on the port would answer for ours: refuse to start instead.
  if curl -s -m 3 -o /dev/null "http://127.0.0.1:$port/health"; then echo "port $port is already in use" >&2; exit 1; fi
  mkdir -p "$work/$name/up" "$work/$name/jobs"
  DATABASE_URL="$PG/$db" BIND_ADDR=127.0.0.1:$port UPLOAD_DIR="$work/$name/up" HOST_JOBS_DIR="$work/$name/jobs" "${@:4}" > "$work/$name.log" 2>&1 &
  pids+=($!)
}

# 1. Template: the demo data (Rust's `api demo load` migrates and seeds first), then one Rust start on it so the startup
#    job passes (no-show cases, quality scores, ...) are already in the template: otherwise each clone's first passes
#    race the replay and the two sides can see different rows. Then the replay staff.
for db in "${PREFIX}_rs" "${PREFIX}_java" "${PREFIX}_tpl"; do sql "DROP DATABASE IF EXISTS $db WITH (FORCE)"; done
sql "CREATE DATABASE ${PREFIX}_tpl"
DATABASE_URL="$PG/${PREFIX}_tpl" UPLOAD_DIR="$work/tpl/up" HOST_JOBS_DIR="$work/tpl/jobs" "$RUST_BIN" demo load > "$work/demo.log" 2>&1
serve tpl "$RUST_PORT" "${PREFIX}_tpl" "$RUST_BIN"
tpl_pid=$!
wait_ready "$RUST_PORT"
sleep "${SETTLE_SECS:-10}"
kill "$tpl_pid"; wait "$tpl_pid" 2>/dev/null || true
"$PSQL" "$PG/${PREFIX}_tpl" -v ON_ERROR_STOP=1 -qc "INSERT INTO staff (id, email, name, password_hash, role, is_owner)
  VALUES ('00000000-0000-7000-8000-00000000a001', 'owner@replay.local', 'Replay Owner', 'x', 'admin', true),
         ('00000000-0000-7000-8000-00000000a002', 'admin@replay.local', 'Replay Admin', 'x', 'admin', false),
         ('00000000-0000-7000-8000-00000000a003', 'consultant@replay.local', 'Replay Consultant', 'x', 'consultant', false)"
# Rust refunds a customer's cancel at once; Java does so only with k08d's switch (feature.auto_refund) on.
"$PSQL" "$PG/${PREFIX}_tpl" -v ON_ERROR_STOP=1 -qc "INSERT INTO settings (key, value) VALUES ('feature.auto_refund', 'true')"
# 2. One clone per server, so the same request sequence meets the same state on each side.
sql "CREATE DATABASE ${PREFIX}_rs TEMPLATE ${PREFIX}_tpl"
sql "CREATE DATABASE ${PREFIX}_java TEMPLATE ${PREFIX}_tpl"
serve rs "$RUST_PORT" "${PREFIX}_rs" "$RUST_BIN"
serve java "$JAVA_PORT" "${PREFIX}_java" "$JAVA" -Xmx512m -jar "$JAVA_JAR"
wait_ready "$RUST_PORT"
wait_ready "$JAVA_PORT"

# 3. Corpus from the Rust source, then the replay. The harness reads ids from the template: rows a job adds on one
#    clone after startup are not seeded rows.
python "$here/gen_corpus.py" "$RUST_BACKEND" "$work/corpus.json"
cd "$root"
CONTRACT_BASE_URL=http://127.0.0.1:$JAVA_PORT CONTRACT_REFERENCE_URL=http://127.0.0.1:$RUST_PORT \
CONTRACT_DATABASE_URL="$PG/${PREFIX}_tpl" CONTRACT_JWT_SECRET="$JWT_SECRET" CONTRACT_DATA_KEY="$DATA_KEY" \
REPLAY_CORPUS="$work/corpus.json" REPLAY_OVERRIDES="$here/overrides.json" REPLAY_REPORT="$report" \
  $GRADLE :contract:test --tests '*ReplayTest' ${GRADLE_ARGS:-} && status=0 || status=$?
echo "report: $report (server logs in $work)"
exit $status
