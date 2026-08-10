# Meridian

Distributed job scheduler — a scaled-down Quartz/Temporal.

**Status:** Phase 5 in progress. Job CRUD + SKIP LOCKED claiming + Redis heartbeats/leader election + leader-only scanning + retry/dead-letter (ADR-0003) + occurrence keys (ADR-0001) + HTTP completion reporting (ADR-0004) + claim-lease reaper (ADR-0005).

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
- Redis 7 (reserved for Phase 3+)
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
│   └── scanning/
│       ├── ScanningEngine.java          # claims due jobs, executes, records
│       └── ScanScheduler.java           # @Scheduled every 5s, leader only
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

## Phases

| Phase | What |
|-------|------|
| 0 | Multi-module split, Docker Compose, Flyway |
| 1 | Job model, CRUD REST, single polling worker |
| 2 | `SELECT ... FOR UPDATE SKIP LOCKED` claiming |
| **3** | **Redis heartbeats + leader election ← current** |
| 4 | Job assignment across workers via Redis |
| 5 | Failure handling (kill -9, reassign, idempotency, dead-letter) |
| 6 | Observability (Actuator, Prometheus, Grafana) + load test |

See `project.md` for full spec.
