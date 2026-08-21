# Meridian

Distributed job scheduler (scaled-down Quartz/Temporal).

## Stack

- **Java 26**, Spring Boot 4.1.0 (WebMVC), Maven 3.9.16 (wrapper: `./mvnw`)
- Starter is `spring-boot-starter-webmvc` (not the old `spring-boot-starter-web`)
- JDBC via `spring-boot-starter-jdbc` + `NamedParameterJdbcTemplate`
- Flyway 11 via `spring-boot-starter-flyway` (versions managed by Spring Boot BOM — do not pin)
- Postgres driver
- No JPA starter — `project.md` specifies Flyway + raw SQL, not Hibernate auto-ddl

## Status

Phase 4 code complete:
- `jobs` / `job_executions` tables via Flyway migration
- `POST /jobs`, `GET /jobs/{id}`, `GET /jobs` via `JobController`
- `ScanningEngine` claims due rows atomically (`UPDATE ... RETURNING *` with `FOR UPDATE SKIP LOCKED` subquery) and round-robins assignments across live workers
- Live workers discovered from Redis `heartbeat:*` keys (`RedisWorkerRegistry`, ADR-0006); local mode assigns to this process only
- Cross-process delivery via per-worker Redis lists (`RedisAssignmentSink` + `AssignmentPoller`), results reported over HTTP (`CompletionReporter`, ADR-0004)
- `LeaderElection` via Redis `SET NX PX` lock, renewed by current holder
- `HeartbeatService` writes `heartbeat:{workerId}` with TTL every 3s
- Only the leader runs the scan loop (`ScanScheduler` checks `leaderElection.isLeader()`)
- `docker-compose.yml` with Postgres 17 + Redis 7
- Tests use Testcontainers for Postgres + Redis (no external infra needed)
- Single module — multi-module split deferred to Phase 0

Phase 5 machinery (retries, occurrence keys, claim-lease reaper) is in place; the chaos-test
deliverable lives in `scripts/chaos-test.sh` (kill -9 a worker mid-flight, assert exactly-once
against Postgres).

Phase 6 observability: `MeridianMetrics` registers domain metrics (workers.active, queue.depth,
jobs.completed/failed, leader.changes) exported at `/actuator/prometheus`; `docker-compose.yml`
runs Prometheus + a provisioned Grafana dashboard (config in `observability/`).

## Plan

`project.md` is the authoritative spec (6 phases). Implement phases in order; each phase depends on the previous one.

## Commands

| Command | Purpose |
|---------|---------|
| `./mvnw spring-boot:run` | Run the app |
| `./mvnw test` | Run tests |
| `./mvnw verify` | Full build including tests |
| `./mvnw clean` | Clean `target/` |

## Key conventions

- **Flyway over JPA auto-ddl** — `project.md` is explicit: write `V{version}__{description}.sql` from the start. Never use `spring.jpa.hibernate.ddl-auto`.
- **Local dev infra** — Postgres + Redis via `docker-compose.yml`.
- **No interfaces with one implementation** — see the `ScanningEngine` class (concrete, no interface). Don't add a redundant interface layer.
- **CI runs tests + chaos test** — `.github/workflows/ci.yml` gates every change on `mvnw verify` and the chaos test (P2 of `docs/prod-readiness-plan.md`); deploy automation still deferred.
- **Idempotency keys** — use `job_id + logical_version`, not execution row ID (Phase 5).
- **No speculative multi-module** — stay single-module until Phase 0 splits it.

## Available skills

Installed via `skills-lock.json`:
- `java-springboot` — Spring Boot conventions
- `spring-boot-testing` — testing patterns for Spring Boot 4 / JUnit 6 / AssertJ
- Various `mattpocock/skills` engineering skills (implement, code-review, diagnosing-bugs, etc.)

## Agent skills

### Issue tracker

Issues and specs live as GitHub issues, managed with the `gh` CLI. See `docs/agents/issue-tracker.md`.

### Triage labels

Five canonical triage roles use the default label strings (`needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`). See `docs/agents/triage-labels.md`.

### Domain docs

Single-context — one `CONTEXT.md` + `docs/adr/` at the repo root. See `docs/agents/domain.md`.
