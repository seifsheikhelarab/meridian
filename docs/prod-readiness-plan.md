# Production readiness plan

Scope decided by grilling session (2026-08-21): few VMs with systemd + Docker, internal-only
trust domain (plain HTTP, no TLS), full single-node-death survival, <40 jobs/s target (scan loop
untouched), Postgres + Redis as containers on one durable VM.

## Phase P1 — Auth (Spring Security)

- Add `spring-boot-starter-security`; one `SecurityFilterChain`:
  - Bearer token from env (`MERIDIAN_API_TOKEN`), constant-time compare, required on
    `/jobs/**` and `/actuator/**`
  - `/actuator/health` stays open — nginx upstream checks need it unauthenticated
- `CompletionReporter` sends the token header; chaos/load scripts pass `-H "Authorization: ..."`
- Tests: 401 without token, 200 with, health reachable anonymously

## Phase P2 — CI (guards everything after)

- `.github/workflows/ci.yml`: ubuntu runner, JDK 26, `./mvnw verify` (Testcontainers works there)
- Port `kill_node()` in `scripts/chaos-test.sh` + `scripts/load-test.sh` from
  netstat/taskkill to a Linux branch using `pkill -f server.port=` (uname guard keeps Windows dev working)
- Second CI job runs `bash scripts/chaos-test.sh` against the built jar

## Phase P3 — HA delivery path

- **Implemented as client-side failover** (deviation from the grilled nginx-per-VM decision):
  `meridian.coordinator.base-url` is a comma-separated candidate list; `CompletionReporter`
  rotates candidates per report and moves to the next on connect failure. Chosen after
  dockerized nginx proved unable to reach host-published ports on Docker Desktop/WSL2
  (`host.docker.internal` and the bridge gateway both dead-end), which made the proxy shape
  untestable on Windows dev boxes. One mechanism, verified everywhere. (A centralized nginx
  proxy conf was briefly kept as an alternative and removed — nothing consumed it; reintroduce
  at deploy time only if failover ever needs to move off the worker process.)
- Job submitters hit any node directly (all nodes serve the API); DNS A-records optional
- Chaos test: killing node 1 now passes — `KILL_NODE=1 bash scripts/chaos-test.sh` is green

## Phase P4 — Packaging + deploy artifacts

- Multi-stage `Dockerfile` (Maven build → JRE 26 runtime image)
- `deploy/` directory: systemd unit for the app jar/container, `docker-compose.prod.yml`
  (Postgres 17 + Redis 7 with volumes), `EnvironmentFile` template (DB creds, API token,
  sink=redis, base-url), chmod-600 root-owned notes
- Config moves fully env-var driven; no secrets in `application.properties`

## Phase P5 — Ops surface

- `POST /jobs/{id}/requeue`: DEAD_LETTER → SCHEDULED, clears claim fields; 409 on non-DEAD_LETTER
- Grafana alert rules in `observability/` (provisioned like the dashboard):
  `meridian_workers_active == 0` for 5m, `meridian_queue_depth` rising over 10m,
  no `meridian_leader_changes` increment in 15m, dead-letter count > 0
- Notifications stay in the Grafana UI (per decision)

## Phase P6 — Backup

- systemd timer: nightly `pg_dump | gzip` piped to S3-compatible bucket (aws-cli/minio-client),
  object-lock or lifecycle rule for retention — `deploy/backup.sh` + `deploy/meridian-backup.{service,timer}`
- **Restore runbook**: on a fresh durable VM, bring up the datastores
  (`docker compose -f deploy/docker-compose.prod.yml up -d`), then:
  1. `aws s3 cp s3://<bucket>/meridian/<stamp>.sql.gz - | gunzip | docker exec -i <pg-container> psql -U meridian -d meridian`
     (into an empty database; Flyway's history table is inside the dump, so no migration step)
  2. Point nodes at it via `/etc/meridian/meridian.env`, restart with systemd
  3. Redis is empty and that is correct: heartbeats reappear within seconds, the leader lock is
     re-contended by any live node, and CLAIMED jobs older than the lease TTL are reclaimed by
     the reaper — in-flight work self-heals, COMPLETED work was durable in Postgres

## Explicitly out of scope (decided)

- TLS/certs — private network trust domain
- Scan-loop throughput work — ceiling documented at ~50 jobs/s
- Vault-style secret management — EnvironmentFile suffices
- Multi-region, autoscaling, per-worker tokens
