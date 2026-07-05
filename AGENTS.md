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

Phase 1 code complete:
- `jobs` / `job_executions` tables via Flyway migration
- `POST /jobs`, `GET /jobs/{id}`, `GET /jobs` via `JobController`
- `ScanningEngine` polls due rows every 5s, executes via `JobHandler`, writes execution row
- `docker-compose.yml` with Postgres 17 + Redis 7 (Redis unused until Phase 3+)
- Single module — multi-module split deferred to Phase 0

## Plan

`project.md` is the authoritative spec (6 phases). Implement phases in order; each phase depends on the previous one.

## Commands

| Command | Purpose |
|---------|---------|
| `JAVA_HOME="/c/Program Files/Java/jdk-26.0.1" ./mvnw spring-boot:run` | Run the app |
| `JAVA_HOME="/c/Program Files/Java/jdk-26.0.1" ./mvnw test` | Run tests |
| `JAVA_HOME="/c/Program Files/Java/jdk-26.0.1" ./mvnw verify` | Full build including tests |
| `./mvnw clean` | Clean `target/` |

## Key conventions

- **Flyway over JPA auto-ddl** — `project.md` is explicit: write `V{version}__{description}.sql` from the start. Never use `spring.jpa.hibernate.ddl-auto`.
- **Local dev infra** — Postgres + Redis via `docker-compose.yml` (not yet created; Phase 0 task).
- **No interfaces with one implementation** — see the `ScanningEngine` class (concrete, no interface). Don't add a redundant interface layer.
- **Idempotency keys** — use `job_id + logical_version`, not execution row ID (Phase 5).
- **No speculative multi-module** — stay single-module until Phase 0 splits it.
- **No speculative CI/deploy** — none planned yet.

## Available skills

Installed via `skills-lock.json`:
- `java-springboot` — Spring Boot conventions
- `spring-boot-testing` — testing patterns for Spring Boot 4 / JUnit 6 / AssertJ
- Various `mattpocock/skills` engineering skills (implement, code-review, diagnosing-bugs, etc.)
