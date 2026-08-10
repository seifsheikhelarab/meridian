# The leader reclaims stale CLAIMED jobs on a configurable lease

A claim is a lease. In cross-process mode (ADR-0004) the coordinator claims a job, pushes the
assignment onto a Redis list, and the job sits in `CLAIMED` until the worker POSTs a completion
report. If the worker dies after BLPOP'ing the assignment — or the report is lost — the job stays
`CLAIMED` forever: no execution row exists (rows are written only by `recordCompletion`), so the
retry path (ADR-0003) never fires and the job is silently lost. ADR-0004 explicitly deferred this
hole to a Phase 5 reaper.

`jobs.claimed_at` now records when the claim happened (stamped by `claimDue`, cleared by
`recordCompletion`). Each leader scan pass reclaims every claim older than the configurable lease
TTL (`meridian.lease.ttl`, default `60s`): an atomic `UPDATE ... FOR UPDATE SKIP LOCKED` flips the
job back to `SCHEDULED` and clears `claimed_at`, so the same scan pass re-delivers it. The reaper
runs inside `ScanScheduler.scan()`, so it is automatically leader-gated, shares the scan's cadence,
and inherits the same test-disabling interval override — no new scheduled task.

Deliberate choices:

- **Occurrence key preserved (ADR-0001).** `claimDue` assigns a key once per fire, and reclaim
  leaves it in place, so the re-delivered assignment carries the same key. If the original worker
  actually completed the side effect but the report was lost, the destination dedupes on the key —
  the reclaimed run is not a new occurrence.
- **Retry budget untouched.** Reclaim does not increment `attempt`; only `recordCompletion` does,
  on real execution outcomes. A crashed worker is not a job failure. Consequence: a job whose worker
  keeps dying before reporting is re-delivered indefinitely — bounding that is left to the
  heartbeat-based targeted reassignment of project.md Phase 5.
- **Lease TTL must exceed expected execution time.** Reclaiming a claim whose worker is merely slow
  can overlap executions; the occurrence key is the mitigation for the double side effect.
