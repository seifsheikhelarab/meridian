# Meridian

Distributed job scheduler — a scaled-down Quartz/Temporal.

**Status:** Phase 4 code complete (worker discovery + round-robin, ADR-0006). Phase 5 machinery (retries, occurrence keys, claim-lease reaper) verified exactly-once by the chaos test at `scripts/chaos-test.sh`. Phase 6 observability (Micrometer → Prometheus → Grafana dashboard) wired up — see [Observability](#observability-phase-6).

## Quick start

```bash
# Start Postgres + Redis
docker compose up -d

# Run the app
JAVA_HOME="/c/Program Files/Java/jdk-26.0.1" ./mvnw spring-boot:run
```

```bash
# Submit a job
curl -X POST http://localhost:8080/jobs \
  -H "Content-Type: application/json" \
  -d '{"jobType":"ONE_SHOT","payload":"{\"url\":\"https://example.com\"}","runAt":"2026-07-05T12:00:00Z"}'

# List jobs
curl http://localhost:8080/jobs

# Get job by ID
curl http://localhost:8080/jobs/{id}
```

Full API contract (fields, validation, status codes): [docs/api.md](docs/api.md).

## Stack

- Java 26, Spring Boot 4.1.0 (WebMVC)
- Postgres 17 + Flyway migrations
- Redis 7 (heartbeats, leader election, assignment lists)
- Micrometer + Prometheus + Grafana (Phase 6)
- Maven 3.9.16 (wrapper: `./mvnw`)

## Project structure

```
src/main/java/com/seifsheikhelarab/meridian/
├── MeridianApplication.java
├── common/
│   ├── JobHandler.java                  # interface for job execution
│   ├── WorkerIdentity.java              # per-process UUID
│   └── model/
│       ├── Job.java                     # job record
│       ├── JobExecution.java            # execution record
│       ├── JobType.java                 # ONE_SHOT | CRON
│       ├── JobStatus.java               # SCHEDULED | CLAIMED | COMPLETED | FAILED
│       └── ExecutionStatus.java         # COMPLETED | FAILED
├── coordinator/
│   ├── db/
│   │   ├── JobRepository.java           # repository interface
│   │   └── JdbcJobRepository.java       # NamedParameterJdbcTemplate impl
│   ├── election/
│   │   └── LeaderElection.java          # Redis SET NX PX lock
│   ├── heartbeat/
│   │   └── HeartbeatService.java        # Redis TTL heartbeat
│   ├── rest/
│   │   └── JobController.java           # POST/GET /jobs, GET /jobs/{id}
│   ├── scanning/
│   │   ├── ScanningEngine.java          # claims due jobs, round-robins workers
│   │   └── ScanScheduler.java           # @Scheduled every 5s, leader only
│   └── workers/
│       ├── WorkerRegistry.java          # live-worker discovery (Phase 4)
│       ├── LocalWorkerRegistry.java     # local mode: this process only
│       └── RedisWorkerRegistry.java     # reads heartbeat: keys
└── worker/
    └── execution/
        └── LoggingJobHandler.java       # log-only handler
```

## Development

```bash
./mvnw test            # run tests
./mvnw verify          # full build
./mvnw clean           # clean target/
```

## Chaos test (Phase 5)

Proves exactly-once execution under worker death: starts 3 nodes in `meridian.assignment.sink=redis`
mode, submits 24 slow jobs (each runs ~3s), force-kills one worker mid-flight, then asserts in
Postgres that every job ran exactly once — none lost, none duplicated — via the claim-lease reaper
(ADR-0005). Fully self-contained: it spins up its own ephemeral Postgres + Redis containers on
ports 5433/6380 and removes them on exit, so your compose services and dev data are never touched.
Requires Docker and Java 26.

```bash
bash scripts/chaos-test.sh
```

## Observability (Phase 6)

Each node exposes Micrometer metrics at `/actuator/prometheus`, scraped by Prometheus and
visualized on a pre-provisioned Grafana dashboard (log in at `:3000` with `admin`/`admin`;
anonymous viewing is enabled). Domain metrics (prefixed `meridian_*`):

| Metric | Type | Meaning |
|---|---|---|
| `meridian_workers_active` | gauge | live workers (heartbeat keys) |
| `meridian_queue_depth` | gauge | assignments waiting in Redis queues |
| `meridian_jobs_completed_total` | counter | terminal completions (rate → jobs/sec) |
| `meridian_jobs_failed_total` | counter | failed executions |
| `meridian_leader_changes_total` | counter | leadership acquisitions |

```bash
docker compose up -d          # starts Postgres, Redis, Prometheus (:9090), Grafana (:3000)
./mvnw spring-boot:run        # run the app (or scripts/chaos-test.sh for a 3-node fleet)
# open http://localhost:3000 → Meridian dashboard
```

Prometheus scrapes `host.docker.internal:8080` + `8081/8082` (the default node and the
multi-node chaos fleet). Config and dashboard live in `observability/`.

## Phases

| Phase | What |
|-------|------|
| 0 | Multi-module split, Docker Compose, Flyway |
| 1 | Job model, CRUD REST, single polling worker |
| 2 | `SELECT ... FOR UPDATE SKIP LOCKED` claiming |
| 3 | Redis heartbeats + leader election |
| 4 | Job assignment across workers via Redis |
| 5 | Failure handling (kill -9, reassign, idempotency, dead-letter) |
| **6** | **Observability (Actuator, Prometheus, Grafana) + load test ← current** |

See `project.md` for full spec.
