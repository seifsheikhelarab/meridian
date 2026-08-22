#!/usr/bin/env bash
#
# Phase 5 chaos test — prove exactly-once execution under worker death (project.md).
#
# Starts NODES identical nodes (one wins leader election, the rest just work) in cross-process
# mode (meridian.assignment.sink=redis), submits JOBS whose handler sleeps for
# JOB_DURATION_MS, waits until every node holds an assignment, then force-kills one worker
# mid-flight (kill -9 semantics; on Windows this is taskkill /F). The claim-lease reaper
# (ADR-0005) reclaims the dead worker's CLAIMED jobs and re-delivers them to the survivors; the
# test then asserts against Postgres that every job ran exactly once — none lost, none
# duplicated.
#
# Fully self-contained: spins up its own ephemeral Postgres + Redis containers on non-default
# ports (5433/6380), seeds nothing from your dev environment, and removes them on exit. Your
# docker-compose services and dev data are never touched.
#
# Usage:  bash scripts/chaos-test.sh
# Env overrides:
#   NODES=3  JOBS=24  KILL_NODE=2  JOB_DURATION_MS=3000  LEASE_TTL=15s
#   SCAN_INTERVAL_MS=1000  POLL_INTERVAL_MS=200  SETTLE_TIMEOUT_S=120
#   PG_PORT=5433  REDIS_PORT=6380  API_PORT=8080
#
# KILL_NODE is 1-based and may be ANY node, including 1: workers report completions to the
# full coordinator URL list and fail over client-side (CompletionReporter), so a dead node
# never strands reports — the exact production shape this test exists to exercise.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# ---- Config (env-overridable) ----
NODES="${NODES:-3}"
JOBS="${JOBS:-24}"
KILL_NODE="${KILL_NODE:-2}"
JOB_DURATION_MS="${JOB_DURATION_MS:-3000}"
LEASE_TTL="${LEASE_TTL:-15s}"
SCAN_INTERVAL_MS="${SCAN_INTERVAL_MS:-1000}"
POLL_INTERVAL_MS="${POLL_INTERVAL_MS:-200}"
SETTLE_TIMEOUT_S="${SETTLE_TIMEOUT_S:-120}"

API_PORT="${API_PORT:-8080}"
# P1 auth: when set, nodes boot with the token and every API curl sends it. Empty = dev mode.
MERIDIAN_API_TOKEN="${MERIDIAN_API_TOKEN:-}"
AUTH=()
[[ -n "$MERIDIAN_API_TOKEN" ]] && AUTH=(-H "Authorization: Bearer $MERIDIAN_API_TOKEN")
PG_PORT="${PG_PORT:-5433}"
REDIS_PORT="${REDIS_PORT:-6380}"
CHAOS_DB=meridian_chaos
LOG_DIR="$ROOT/target/chaos"
JAR="$ROOT/target/meridian-0.0.1-SNAPSHOT.jar"

PG_CONTAINER=meridian-chaos-pg
REDIS_CONTAINER=meridian-chaos-redis
PG_USER=meridian
PG_PASS=meridian

pg() { docker exec "$PG_CONTAINER" psql -U "$PG_USER" -d "$CHAOS_DB" -t -A -c "$1"; }

log()  { printf '\033[1;34m[chaos]\033[0m %s\n' "$*"; }
fail() { printf '\033[1;31m[chaos] FAIL:\033[0m %s\n' "$*"; exit 1; }

# Force-kill the node JVM listening on a port. Windows: netstat finds the PID (MSYS pids from
# `$!` go stale for native java.exe) and taskkill ends it. Linux (CI): pkill matches the
# --server.port argument, anchored with a trailing space so :8080 can't match :80800.
# Returns 1 if nothing is listening on the port.
IS_WINDOWS=false
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) IS_WINDOWS=true ;; esac

kill_node() {
  local port=$1
  if [[ "$IS_WINDOWS" == "true" ]]; then
    local pid
    pid=$(netstat -ano | awk -v p=":$port" '$4 == "LISTENING" && $2 ~ p "$" {print $5}' | sort -u | head -1)
    if [[ -n "$pid" ]]; then
      taskkill //F //PID "$pid" >/dev/null 2>&1
      log "force-killed java on :$port (Windows pid $pid)"
      return 0
    fi
    return 1
  fi
  if pkill -f -- "--server\\.port=$port "; then
    log "force-killed java on :$port (pkill)"
    return 0
  fi
  return 1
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
  command -v netstat  >/dev/null || fail "netstat is required (for taskkill of node JVMs)"
  command -v taskkill >/dev/null || fail "taskkill is required"
else
  command -v pkill    >/dev/null || fail "pkill is required (to kill node JVMs)"
fi

# ---- 1. Build (rebuild when missing, not a Boot jar, or sources are newer) ----
if [[ ! -f "$JAR" ]] || ! jar tf "$JAR" 2>/dev/null | grep -q 'BOOT-INF/' ||
    find src pom.xml -newer "$JAR" -print -quit | grep -q .; then
  log "Building $JAR..."
  ./mvnw -q -DskipTests package
fi

# ---- 2. Ephemeral Postgres + Redis (removed on exit) ----
# Remove leftovers from a hard-killed previous run before checking ports.
docker rm -f "$PG_CONTAINER" "$REDIS_CONTAINER" >/dev/null 2>&1 || true
# Kill leftover node JVMs from a previous (possibly aborted) run: they would hold the API
# ports and serve stale code against this run's fresh infra, poisoning every assertion.
for i in $(seq 1 "$NODES"); do
  kill_node $((API_PORT + i - 1)) >/dev/null 2>&1 || true
done
(timeout 1 bash -c "echo > /dev/tcp/localhost/$PG_PORT") 2>/dev/null && \
  fail "port $PG_PORT is in use — set PG_PORT to a free port"
(timeout 1 bash -c "echo > /dev/tcp/localhost/$REDIS_PORT") 2>/dev/null && \
  fail "port $REDIS_PORT is in use — set REDIS_PORT to a free port"

log "Starting dedicated chaos Postgres (:$PG_PORT) + Redis (:$REDIS_PORT)..."
docker run -d --name "$PG_CONTAINER" \
  -e POSTGRES_USER="$PG_USER" -e POSTGRES_PASSWORD="$PG_PASS" -e POSTGRES_DB="$CHAOS_DB" \
  -p "$PG_PORT:5432" postgres:17 >/dev/null
docker run -d --name "$REDIS_CONTAINER" -p "$REDIS_PORT:6379" redis:7-alpine >/dev/null

# Poll until the chaos DB actually answers a query — pg_isready can succeed on the socket
# while the server is still initializing ("the database system is starting up").
ready=0
for _ in $(seq 1 60); do
  if docker exec "$PG_CONTAINER" psql -U "$PG_USER" -d "$CHAOS_DB" -t -A -c 'SELECT 1' >/dev/null 2>&1; then
    ready=1
    break
  fi
  sleep 1
done
[[ "$ready" == "1" ]] || fail "chaos Postgres did not become ready"

# P3 HA: workers report completions to a comma-separated coordinator list and fail over
# client-side (CompletionReporter), so ANY node can be killed — including node 1.
COORDINATOR_URLS=$(for i in $(seq 1 "$NODES"); do printf 'http://localhost:%s,' "$((API_PORT + i - 1))"; done)
COORDINATOR_URLS="${COORDINATOR_URLS%,}"

# ---- 3. Start nodes ----
mkdir -p "$LOG_DIR"
COMMON_ARGS=(
  --spring.datasource.url="jdbc:postgresql://localhost:$PG_PORT/$CHAOS_DB"
  --spring.datasource.username="$PG_USER"
  --spring.datasource.password="$PG_PASS"
  --spring.data.redis.port="$REDIS_PORT"
  --meridian.assignment.sink=redis
  --meridian.lease.ttl="$LEASE_TTL"
  --meridian.scan.interval="$SCAN_INTERVAL_MS"
  --meridian.worker.poll-interval-ms="$POLL_INTERVAL_MS"
  --meridian.handler.job-duration-ms="$JOB_DURATION_MS"
  --meridian.coordinator.base-url="$COORDINATOR_URLS"
  --meridian.api.token="$MERIDIAN_API_TOKEN"
)
# Node 1 boots alone: concurrent Flyway baselines against a fresh empty DB race
# ("already exists, and is empty"). Once node 1 has migrated, the rest can start in parallel.
log "Starting node 1 on :$API_PORT (log: $LOG_DIR/node1.log)"
java -jar "$JAR" --server.port="$API_PORT" "${COMMON_ARGS[@]}" > "$LOG_DIR/node1.log" 2>&1 &

# The log is freshly truncated by this run, so a "Started" line can only come from OUR node —
# unlike a curl to the port, which a leftover process from a previous run could answer.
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
  java -jar "$JAR" --server.port="$port" "${COMMON_ARGS[@]}" > "$LOG_DIR/node$i.log" 2>&1 &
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
log "All $NODES nodes up; node 1 (leader + API) on :$API_PORT"

# ---- 4. Submit jobs ----
log "Submitting $JOBS jobs (each runs ~${JOB_DURATION_MS}ms)..."
for _ in $(seq 1 "$JOBS"); do
  code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "http://localhost:$API_PORT/jobs" \
    -H 'Content-Type: application/json' "${AUTH[@]}" \
    -d '{"jobType":"ONE_SHOT","payload":"{\"url\":\"https://chaos.example.com\"}"}')
  [[ "$code" == "201" ]] || fail "job submission returned HTTP $code"
done

# ---- 5. Wait until work is in flight on every node ----
# Each claimed job is assigned round-robin immediately, so once NODES jobs are CLAIMED every
# node holds at least one assignment (queued or executing) — the kill below is guaranteed to
# hit a node with real work.
log "Waiting for work to reach all $NODES nodes..."
claimed=0
for _ in $(seq 1 30); do
  claimed=$(pg "SELECT count(*) FROM jobs WHERE status='CLAIMED'")
  [[ "$claimed" -ge "$NODES" ]] && break
  sleep 1
done
[[ "$claimed" -ge "$NODES" ]] || fail "only $claimed job(s) CLAIMED after 30s — work never reached all nodes"

# ---- 6. Force-kill a worker mid-flight ----
kill_port=$((API_PORT + KILL_NODE - 1))
log "kill -9 node $KILL_NODE (port :$kill_port) mid-flight — $claimed jobs CLAIMED"
kill_node "$kill_port" || fail "node $KILL_NODE (port :$kill_port) was already dead — the kill window was missed"

# ---- 7. Wait for the reaper to reclaim + re-deliver + drain ----
log "Waiting up to ${SETTLE_TIMEOUT_S}s for every job to reach COMPLETED..."
open=0
deadline=$((SECONDS + SETTLE_TIMEOUT_S))
while (( SECONDS < deadline )); do
  open=$(pg "SELECT count(*) FROM jobs WHERE status <> 'COMPLETED'")
  [[ "$open" == "0" ]] && break
  sleep 3
done
if [[ "$open" != "0" ]]; then
  echo "--- jobs still not COMPLETED ---"
  pg "SELECT status, count(*) FROM jobs GROUP BY status"
  fail "$open job(s) never reached COMPLETED within ${SETTLE_TIMEOUT_S}s"
fi

# ---- 8. Assert exactly-once ----
total=$(pg "SELECT count(*) FROM jobs")
rows=$(pg "SELECT count(*) FROM job_executions")
dupes=$(pg "SELECT count(*) FROM (SELECT job_id FROM job_executions GROUP BY job_id HAVING count(*) <> 1) d")
failed_rows=$(pg "SELECT count(*) FROM job_executions WHERE status <> 'COMPLETED'")

echo
echo "=== chaos test results ==="
echo "jobs submitted  : $JOBS"
echo "jobs in db      : $total        (none lost: expect $JOBS)"
echo "jobs COMPLETED  : $total        (none stuck: expect $JOBS)"
echo "execution rows  : $rows         (exactly once per job: expect $JOBS)"
echo "jobs run >once  : $dupes        (no duplicates: expect 0)"
echo "failed execs    : $failed_rows  (expect 0)"

[[ "$total" == "$JOBS" ]]     || fail "job count $total != $JOBS — jobs lost"
[[ "$rows" == "$JOBS" ]]      || fail "execution rows $rows != $JOBS — expected exactly one per job"
[[ "$dupes" == "0" ]]         || fail "$dupes job(s) executed more than once — duplicates!"
[[ "$failed_rows" == "0" ]]   || fail "$failed_rows failed execution(s)"

printf '\033[1;32m[chaos] PASS\033[0m — %s jobs ran exactly once; worker %s was force-killed mid-flight.\n' "$JOBS" "$KILL_NODE"
