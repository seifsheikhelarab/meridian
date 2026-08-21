#!/usr/bin/env bash
#
# Phase 6 load test — submit hundreds of jobs across 3 workers and confirm correctness
# holds under load (project.md): none lost, none duplicated, all COMPLETED.
#
# Starts NODES identical nodes in cross-process mode (meridian.assignment.sink=redis),
# submits JOBS jobs as fast as curl allows, then waits for the queue to drain and asserts
# exactly-once against Postgres. Reports wall-clock throughput at the end.
#
# Fully self-contained: spins up its own ephemeral Postgres + Redis on non-default ports
# (5434/6381), removes them on exit. Dev infra untouched. No chaos here — nothing is
# killed; see chaos-test.sh for the failure-injection counterpart.
#
# Usage:  bash scripts/load-test.sh
# Env overrides:
#   NODES=3  JOBS=500  JOB_DURATION_MS=0  SCAN_INTERVAL_MS=200  POLL_INTERVAL_MS=100
#   SETTLE_TIMEOUT_S=600  PG_PORT=5434  REDIS_PORT=6381  API_PORT=8080

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# ---- Config (env-overridable) ----
NODES="${NODES:-3}"
JOBS="${JOBS:-500}"
JOB_DURATION_MS="${JOB_DURATION_MS:-0}"
SCAN_INTERVAL_MS="${SCAN_INTERVAL_MS:-200}"
POLL_INTERVAL_MS="${POLL_INTERVAL_MS:-100}"
SETTLE_TIMEOUT_S="${SETTLE_TIMEOUT_S:-600}"

API_PORT="${API_PORT:-8080}"
# P1 auth: when set, nodes boot with the token and every API curl sends it. Empty = dev mode.
MERIDIAN_API_TOKEN="${MERIDIAN_API_TOKEN:-}"
AUTH=()
[[ -n "$MERIDIAN_API_TOKEN" ]] && AUTH=(-H "Authorization: Bearer $MERIDIAN_API_TOKEN")
PG_PORT="${PG_PORT:-5434}"
REDIS_PORT="${REDIS_PORT:-6381}"
LOAD_DB=meridian_load
LOG_DIR="$ROOT/target/load"
JAR="$ROOT/target/meridian-0.0.1-SNAPSHOT.jar"

PG_CONTAINER=meridian-load-pg
REDIS_CONTAINER=meridian-load-redis
PG_USER=meridian
PG_PASS=meridian

pg() { docker exec "$PG_CONTAINER" psql -U "$PG_USER" -d "$LOAD_DB" -t -A -c "$1"; }

log()  { printf '\033[1;34m[load]\033[0m %s\n' "$*"; }
fail() { printf '\033[1;31m[load] FAIL:\033[0m %s\n' "$*"; exit 1; }

IS_WINDOWS=false
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) IS_WINDOWS=true ;; esac

kill_node() {
  local port=$1
  if [[ "$IS_WINDOWS" == "true" ]]; then
    local pid
    pid=$(netstat -ano | awk -v p=":$port" '$4 == "LISTENING" && $2 ~ p "$" {print $5}' | sort -u | head -1)
    if [[ -n "$pid" ]]; then
      taskkill //F //PID "$pid" >/dev/null 2>&1 || true
    fi
    return 0
  fi
  pkill -f -- "--server\\.port=$port " >/dev/null 2>&1 || true
}

cleanup() {
  for i in $(seq 1 "$NODES"); do
    kill_node $((API_PORT + i - 1)) >/dev/null 2>&1 || true
  done
  docker rm -f "$PG_CONTAINER" "$REDIS_CONTAINER" >/dev/null 2>&1 || true
}
trap cleanup EXIT

# ---- 0. Preflight ----
command -v docker      >/dev/null || fail "docker is required"
command -v curl        >/dev/null || fail "curl is required"
java -version >/dev/null 2>&1 || fail "java (26) is required"
if [[ "$IS_WINDOWS" == "true" ]]; then
  command -v netstat  >/dev/null || fail "netstat is required (for cleanup of node JVMs)"
  command -v taskkill >/dev/null || fail "taskkill is required"
else
  command -v pkill    >/dev/null || fail "pkill is required (to clean up node JVMs)"
fi

# ---- 1. Build (rebuild when missing, not a Boot jar, or sources are newer) ----
if [[ ! -f "$JAR" ]] || ! jar tf "$JAR" 2>/dev/null | grep -q 'BOOT-INF/' ||
    find src pom.xml -newer "$JAR" -print -quit | grep -q .; then
  log "Building $JAR..."
  ./mvnw -q -DskipTests package
fi

# ---- 2. Ephemeral Postgres + Redis (removed on exit) ----
docker rm -f "$PG_CONTAINER" "$REDIS_CONTAINER" >/dev/null 2>&1 || true
for i in $(seq 1 "$NODES"); do
  kill_node $((API_PORT + i - 1)) >/dev/null 2>&1 || true
done
(timeout 1 bash -c "echo > /dev/tcp/localhost/$PG_PORT") 2>/dev/null && \
  fail "port $PG_PORT is in use — set PG_PORT to a free port"
(timeout 1 bash -c "echo > /dev/tcp/localhost/$REDIS_PORT") 2>/dev/null && \
  fail "port $REDIS_PORT is in use — set REDIS_PORT to a free port"

log "Starting dedicated load-test Postgres (:$PG_PORT) + Redis (:$REDIS_PORT)..."
docker run -d --name "$PG_CONTAINER" \
  -e POSTGRES_USER="$PG_USER" -e POSTGRES_PASSWORD="$PG_PASS" -e POSTGRES_DB="$LOAD_DB" \
  -p "$PG_PORT:5432" postgres:17 >/dev/null
docker run -d --name "$REDIS_CONTAINER" -p "$REDIS_PORT:6379" redis:7-alpine >/dev/null

ready=0
for _ in $(seq 1 60); do
  if docker exec "$PG_CONTAINER" psql -U "$PG_USER" -d "$LOAD_DB" -t -A -c 'SELECT 1' >/dev/null 2>&1; then
    ready=1
    break
  fi
  sleep 1
done
[[ "$ready" == "1" ]] || fail "load-test Postgres did not become ready"

# ---- 3. Start nodes ----
mkdir -p "$LOG_DIR"
COMMON_ARGS=(
  --spring.datasource.url="jdbc:postgresql://localhost:$PG_PORT/$LOAD_DB"
  --spring.datasource.username="$PG_USER"
  --spring.datasource.password="$PG_PASS"
  --spring.data.redis.port="$REDIS_PORT"
  --meridian.assignment.sink=redis
  --meridian.scan.interval="$SCAN_INTERVAL_MS"
  --meridian.worker.poll-interval-ms="$POLL_INTERVAL_MS"
  --meridian.handler.job-duration-ms="$JOB_DURATION_MS"
  --meridian.coordinator.base-url="http://localhost:$API_PORT"
  --meridian.api.token="$MERIDIAN_API_TOKEN"
)
# Node 1 boots alone: concurrent Flyway baselines against a fresh empty DB race
# ("already exists, and is empty"). Once node 1 has migrated, the rest can start in parallel.
log "Starting node 1 on :$API_PORT (log: $LOG_DIR/node1.log)"
java -Xms128m -Xmx256m -jar "$JAR" --server.port="$API_PORT" "${COMMON_ARGS[@]}" > "$LOG_DIR/node1.log" 2>&1 &

for _ in $(seq 1 90); do
  grep -aq 'Started MeridianApplication' "$LOG_DIR/node1.log" 2>/dev/null && break
  sleep 1
done
if ! grep -aq 'Started MeridianApplication' "$LOG_DIR/node1.log" 2>/dev/null; then
  echo "--- tail of $LOG_DIR/node1.log ---"
  tail -20 "$LOG_DIR/node1.log" || true
  fail "node 1 did not finish starting on :$API_PORT"
fi

for i in $(seq 2 "$NODES"); do
  port=$((API_PORT + i - 1))
  log "Starting node $i on :$port (log: $LOG_DIR/node$i.log)"
  java -Xms128m -Xmx256m -jar "$JAR" --server.port="$port" "${COMMON_ARGS[@]}" > "$LOG_DIR/node$i.log" 2>&1 &
done

for _ in $(seq 1 90); do
  up=1
  for i in $(seq 2 "$NODES"); do
    grep -aq 'Started MeridianApplication' "$LOG_DIR/node$i.log" 2>/dev/null || { up=0; break; }
  done
  [[ "$up" == "1" ]] && break
  sleep 1
done
[[ "$up" == "1" ]] || fail "not all nodes finished starting within 90s"
curl -sf "http://localhost:$API_PORT/actuator/health" >/dev/null 2>&1 || fail "coordinator not healthy on :$API_PORT"

# Heartbeats refresh every 3s; wait until the registry actually sees the full fleet so the
# reported count isn't a stale 1 from the moment node 1 came up alone.
workers=0
for _ in $(seq 1 30); do
  workers=$(curl -s "${AUTH[@]}" "http://localhost:$API_PORT/actuator/prometheus" | grep '^meridian_workers_active ' | awk '{print $2}')
  [[ "${workers%.*}" -ge "$NODES" ]] && break
  sleep 1
done
log "All $NODES nodes up ($workers workers registered); node 1 (leader + API) on :$API_PORT"

# ---- 4. Submit jobs ----
log "Submitting $JOBS jobs..."
submit_start=$SECONDS
for n in $(seq 1 "$JOBS"); do
  code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "http://localhost:$API_PORT/jobs" \
    -H 'Content-Type: application/json' "${AUTH[@]}" \
    -d "{\"jobType\":\"ONE_SHOT\",\"payload\":\"{\\\"n\\\":$n}\"}")
  [[ "$code" == "201" ]] || fail "job submission #$n returned HTTP $code"
done
log "Submitted in $((SECONDS - submit_start))s"

# ---- 5. Wait for the queue to drain ----
log "Waiting up to ${SETTLE_TIMEOUT_S}s for every job to reach COMPLETED..."
open=1
drain_start=$SECONDS
while (( SECONDS - drain_start < SETTLE_TIMEOUT_S )); do
  open=$(pg "SELECT count(*) FROM jobs WHERE status <> 'COMPLETED'")
  [[ "$open" == "0" ]] && break
  (( SECONDS % 15 == 0 )) && log "  ... $open job(s) still open (${SECONDS}s elapsed)"
  sleep 3
done
if [[ "$open" != "0" ]]; then
  pg "SELECT status, count(*) FROM jobs GROUP BY status"
  fail "$open job(s) never reached COMPLETED within ${SETTLE_TIMEOUT_S}s"
fi
elapsed=$((SECONDS - drain_start))

# ---- 6. Assert exactly-once + report throughput ----
total=$(pg "SELECT count(*) FROM jobs")
rows=$(pg "SELECT count(*) FROM job_executions")
dupes=$(pg "SELECT count(*) FROM (SELECT job_id FROM job_executions GROUP BY job_id HAVING count(*) <> 1) d")
failed_rows=$(pg "SELECT count(*) FROM job_executions WHERE status <> 'COMPLETED'")
by_worker=$(pg "SELECT worker_id, count(*) FROM job_executions GROUP BY worker_id ORDER BY 2 DESC")

echo
echo "=== load test results ==="
echo "jobs submitted  : $JOBS"
echo "jobs in db      : $total        (none lost: expect $JOBS)"
echo "jobs COMPLETED  : $total        (none stuck: expect $JOBS)"
echo "execution rows  : $rows         (exactly once per job: expect $JOBS)"
echo "jobs run >once  : $dupes        (no duplicates: expect 0)"
echo "failed execs    : $failed_rows  (expect 0)"
echo
echo "=== throughput ==="
echo "drain time      : ${elapsed}s for $JOBS jobs (~$((JOBS / (elapsed > 0 ? elapsed : 1))) jobs/sec end-to-end)"
echo "scan interval   : ${SCAN_INTERVAL_MS}ms x batch 10 => theoretical claim ceiling $((1000 * 10 / SCAN_INTERVAL_MS))/sec"
echo
echo "=== distribution ==="
echo "$by_worker"

[[ "$total" == "$JOBS" ]]     || fail "job count $total != $JOBS — jobs lost"
[[ "$rows" == "$JOBS" ]]      || fail "execution rows $rows != $JOBS — expected exactly one per job"
[[ "$dupes" == "0" ]]         || fail "$dupes job(s) executed more than once — duplicates!"
[[ "$failed_rows" == "0" ]]   || fail "$failed_rows failed execution(s)"

printf '\033[1;32m[load] PASS\033[0m — %s jobs drained exactly-once in %ss across %s workers.\n' "$JOBS" "$elapsed" "$NODES"
