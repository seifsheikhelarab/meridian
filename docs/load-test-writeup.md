# Phase 6 load test — what broke and how it was fixed

Run: `bash scripts/load-test.sh` — 500 jobs, 3 nodes, cross-process mode (Redis assignment +
HTTP completion reports), dedicated ephemeral Postgres + Redis.

## Results

```
jobs submitted  : 500
jobs COMPLETED  : 500        (none lost)
execution rows  : 500        (exactly once per job)
jobs run >once  : 0          (no duplicates)
failed execs    : 0

distribution    : 167 / 167 / 166 across the 3 workers (round-robin)
drain time      : 3s for the final backlog (claim ceiling: batch 10 x 5 ticks/s = 50/s)
submit time     : 215s — client-side curl loop is the bottleneck (~2.3 req/s), not the scheduler;
                  most jobs drained inline while submission was still running
```

Correctness held under load: no lost jobs, no duplicates, no failures, even-RR distribution.

## What broke

### 1. Execution rows attributed to the wrong worker

**Symptom:** first run PASSED every correctness assertion, but `GROUP BY worker_id` showed a
single UUID owning all 500 executions — while node logs clearly showed ~170 executions per node.

**Root cause:** `JdbcJobRepository.recordCompletion` stamped the *coordinator's*
`WorkerIdentity` into `job_executions.worker_id`. In cross-process mode every worker reports
completions over HTTP to the leader (ADR-0004), so the row being written belongs to whichever
process holds the API port — always node 1. Silent observability lie: correctness assertions
couldn't catch it because they don't look at attribution.

**Fix:** the assigned claim holder was already persisted by `recordDelivery` (`jobs.worker_id`),
so `recordCompletion` now reads it back from the same `UPDATE ... RETURNING attempt, worker_id`
it already ran — one query, no new round trip. In-process mode never records a delivery (the
coordinator IS the worker there), so it falls back to the local identity. Distribution went from
`1 worker | 500 jobs` to `167 / 167 / 166`.

Lesson: an end-to-end test that asserts counts can still ship with attribution bugs — assert
*who did the work*, not just *that work happened*.

### 2. Flyway baseline race on simultaneous cold start

**Symptom:** second run failed before submitting anything: nodes 2 and 3 died at boot with
`Unable to baseline schema history table ... as it already exists, and is empty`.

**Root cause:** all three nodes started in parallel against a fresh empty database. Each saw an
empty schema and tried to create + baseline `flyway_schema_history` concurrently; one won, the
others crashed. First run got lucky on timing — a flake waiting to happen in both scripts.

**Fix:** scripts now boot node 1 alone, wait for its `Started MeridianApplication` line (schema
migrated), then start the remaining nodes in parallel (`scripts/load-test.sh`,
`scripts/chaos-test.sh`). Deterministic, no app-code workaround needed — this is a deployment
topology concern, not a Flyway config bug.

### 3. Testcontainers flakes under Docker Desktop load

Two suite runs failed with `Container startup failed for image postgres:17` after 200-370s —
pure infra timeout while Docker Desktop was busy, zero relation to code changes. Both classes
green on isolated retry (55/55 total). CI takeaway: give Testcontainers a startup timeout budget
and treat container-launch errors as retryable infrastructure noise, not regressions.

## Throughput notes

The scan loop claims `BATCH_SIZE=10` per tick; at `scan.interval=200ms` that caps claiming at
~50 jobs/s regardless of fleet size — the observed 3s final-drain for ~150 remaining jobs matches.
Scaling past that means raising batch size or shrinking the interval, both config-only today.
Submission was client-bound (~2.3 req/s through a sequential curl loop); a parallel submitter
would push the ingest path much harder than the scheduler ever felt here.
