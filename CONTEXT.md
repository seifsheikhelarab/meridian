# Meridian

A distributed job scheduler.

## Language

**Worker** (also **Node**):
A JVM process running the Meridian binary. All nodes run identical code. One node wins leader election and also executes assigned jobs; the rest only execute assigned jobs.
_Avoid_: Server, instance, agent

**Job**:
A job definition. For one-shot jobs, `jobs.status` tracks the overall lifecycle: `scheduled → claimed → completed | dead_letter`. For cron jobs, `jobs.status` is a schedule-health flag: `active → paused | disabled`; `dead_letter` means N consecutive fires failed, not "done."
_Avoid_: Task (reserved for a future concept)

**Job Execution**:
A single attempt at running a job. Per-fire trackable. Status is always terminal: `completed | failed`. Multiple executions exist per job (retries, cron fires). Each execution has its own `attempt` number and `worker_id`.
_Avoid_: Run, invocation

**Coordinator** (module):
Service module. Runs REST controllers, leader election, and the scan/assign loop. Strictly assign-only — never executes jobs. Communicates with workers via an `AssignmentSink` interface defined in `common`.
_Avoid_: scheduler-api, control-plane

**AssignmentSink**:
Interface in `common` that bridges coordinator and worker. Phase 1-2 uses `LocalAssignmentSink` (same-process direct call); Phase 3+ swaps to `RedisAssignmentSink` (cross-process). This keeps the coordinator module free of execution concerns.

**Worker Identity**:
An ephemeral UUID generated at each worker startup. Used as `workerId` in heartbeats, execution rows, and assignment targets. Not stable across restarts — reassignment queries match on this UUID, so a restarted worker never claims old in-flight executions.

**Dead Letter**:
Terminal state for both one-shot and cron jobs. One-shot: never retried. Cron: schedule paused — coordinator stops creating new fires. Only an admin action (`POST /jobs/{id}/requeue` or manual DB update) can bring a job out of dead-letter.
_Avoid_: Just "dead" (ambiguous with successful completion)

**Retry (per-occurrence)**:
Each occurrence has its own independent retry budget (`jobs.max_retries`, nullable with system default). Attempts are tracked as separate rows sharing the same `occurrence_key`. Backoff: exponential with jitter, computed as `next_attempt_at = now + min(base * 2^attempt, cap) + jitter`. The coordinator initiates retries — worker never writes execution rows or touches scheduling.

**Consecutive-Failure Counter** (cron only):
A separate counter on the `jobs` row, distinct from per-occurrence `attempt`. Tracks how many consecutive fires have exhausted their retry budget. Configurable threshold via `jobs.max_consecutive_failures` column (nullable, system default). Resets when a fire succeeds. Exceeding the threshold triggers dead_letter — the only automatic status transition.

**Paused** (cron only):
Manual admin action that stops the coordinator from scanning this schedule. Only way out is `POST /jobs/{id}/resume`. Not automatic — separate from dead_letter.

**Occurrence Key** (formerly `logical_version`):
An idempotency key on `job_executions`, one per due fire. Does NOT increment on retry/reassign — stays fixed across all attempts for that fire. This protects against split-brain: if worker A (slow but alive) and worker B (reassigned) both call the side-effect, the same key lets the destination dedupe. Two layers: (1) internal check — query `job_executions` for a completed attempt with this key before executing; (2) external dedup — destination service checks the key atomically at side-effect time.

**Worker** (module):
Service module. Pulls job assignments and executes them. Does not scan, assign, or elect. Depends on `common` only, not on `coordinator`.
