# Distributed job scheduler

Basically a scaled-down Quartz/Temporal:

Nodes register as workers, heartbeat via Redis
Leader election (simple: Redis lock with TTL, or ZooKeeper/etcd if you want to go further)
Jobs get sharded across workers, with retry/backoff on failure
Persist job state and history in Postgres, expose status via REST
Kill a worker mid-job on purpose, verify rebalancing actually works

**Phase 0 — Setup (day 1)**

- Multi-module project: `common` (DTOs, entities), `scheduler-api` (leader-eligible, REST), `worker`
- Postgres + Redis via Docker Compose, one `docker-compose.yml` for local dev
- Flyway migrations from the start, not JPA auto-ddl
- Skeleton: one health endpoint per module, confirm both connect to Postgres/Redis before writing real logic

**Phase 1 — Job model, no coordination (days 2-3)**

- Schema: `jobs` table (id, type, payload jsonb, cron_expr or run_at, status, created_at)
- `job_executions` table (id, job_id, worker_id, started_at, finished_at, status, attempt)
- REST: POST /jobs (create), GET /jobs/{id}, GET /jobs (list + status)
- Single worker process: `@Scheduled(fixedDelay=...)` polls `jobs` for due rows, runs them synchronously, writes execution row
- Deliverable: submit a job via curl, watch it execute and log a result. No Redis yet.

**Phase 2 — Job claiming with SKIP LOCKED (days 3-4)**

- Replace "run it directly" with a claim step: `SELECT * FROM jobs WHERE status='due' FOR UPDATE SKIP LOCKED LIMIT N`
- Wrap claim+status-update in one transaction so a job can't be claimed twice
- Still one worker, but now the claim mechanism is correct under concurrency — test this by running two worker instances against the same DB and confirming no duplicate execution

**Phase 3 — Redis heartbeats and leader election (days 5-7)**

- Each worker on startup writes `heartbeat:{workerId}` with a TTL, refreshed every N seconds via `@Scheduled`
- Leader election: `SET scheduler:leader {workerId} NX PX 10000`, renewed only by the current holder; on renewal failure, step down
- Only the leader runs the job-scanning loop (Phase 2 logic moves here); non-leaders just heartbeat and wait for assignments
- Deliverable: start 3 worker instances, confirm exactly one becomes leader, kill it, confirm another takes over within the TTL window

**Phase 4 — Job assignment across workers (days 7-9)**

- Leader reads live worker list from Redis (any `heartbeat:*` key not expired)
- Assignment strategy: round-robin first, least-loaded later if you want it
- Leader writes assignment to a per-worker Redis list (`assigned:{workerId}`) or a `worker_id` column on the job_executions row
- Worker polls its own assignment source and executes

**Phase 5 — Failure handling (days 9-12, the actual point of the project)**

- Kill a worker mid-job (kill -9, not graceful shutdown)
- Leader detects missing heartbeat, finds in-flight executions for that worker, reassigns them
- Add idempotency key per execution attempt so a reassigned job doesn't double-run side effects (dedupe on job_id + logical version, not just execution row id)
- Add max-retry and dead-letter status for jobs that keep failing
- Deliverable: write an actual test script that kills workers on a timer while jobs are running, then assert afterward: every job ran exactly once to completion, none lost, none duplicated

**Phase 6 — Observability and load (days 12-14)**

- Spring Actuator + Micrometer, export to Prometheus, basic Grafana dashboard: active workers, jobs/sec, queue depth, leader changes
- Load test: k6 or a simple script submitting 500-1000 jobs, 3 workers, watch throughput and confirm correctness holds under load
- Write up what broke and how you fixed it — this writeup is the actual interview material, more than the code
