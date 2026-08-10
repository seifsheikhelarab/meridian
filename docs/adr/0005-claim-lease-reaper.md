# The leader reclaims CLAIMED jobs whose worker has died, on a configurable lease

A claim is a lease. In cross-process mode (ADR-0004) the coordinator claims a job, pushes the
assignment onto a Redis list, and the job sits in `CLAIMED` until the worker POSTs a completion
report. If the worker dies after BLPOP'ing the assignment — or the report is lost — the job stays
`CLAIMED` forever: no execution row exists (rows are written only by `recordCompletion`), so the
retry path (ADR-0003) never fires and the job is silently lost. ADR-0004 explicitly deferred this
hole to a Phase 5 reaper.

`jobs.claimed_at` records when the claim happened (stamped by `claimDue`, cleared by
`recordCompletion`), and `jobs.worker_id` (V6) records which worker the claim was delivered to
(stamped by the coordinator after a successful cross-process enqueue, cleared on reclaim). Each
leader scan pass reclaims every claim that is older than the configurable lease TTL
(`meridian.lease.ttl`, default `60s`) **and whose worker is not among the live heartbeat fleet**
(the `heartbeat:*` keys): an atomic `UPDATE ... FOR UPDATE SKIP LOCKED` flips the job back to
`SCHEDULED` and clears `claimed_at`/`worker_id`, so the same scan pass re-delivers it. The reaper
runs inside `ScanScheduler.scan()`, so it is automatically leader-gated, shares the scan's cadence,
and inherits the same test-disabling interval override — no new scheduled task.

Deliberate choices:

- **Liveness, not age, is the reclaim trigger.** A claim older than the TTL but held by a worker
  that is still heartbeating is *never* reclaimed: the assignment may be sitting in that worker's
  Redis queue behind other jobs (queue depth is unbounded), and reclaiming on age alone would
  double-deliver and double-execute it. Only once the worker's heartbeat expires (TTL 10s, refreshed
  every 3s) do its claims become reclaimable, after the lease TTL has additionally elapsed — so the
  lease bounds how long a dead worker's claims linger, not how long a live worker may work. The one
  exception: claims with an unknown worker (`worker_id` NULL — e.g. the coordinator crashed between
  enqueue and stamping) are reclaimed once stale, erring toward "none lost"; the occurrence key
  (ADR-0001) dedupes any overlap.
- **Occurrence key preserved (ADR-0001).** `claimDue` assigns a key once per fire, and reclaim
  leaves it in place, so the re-delivered assignment carries the same key. If the original worker
  actually completed the side effect but the report was lost, the destination dedupes on the key —
  the reclaimed run is not a new occurrence.
- **Retry budget untouched.** Reclaim does not increment `attempt`; only `recordCompletion` does,
  on real execution outcomes. A crashed worker is not a job failure. Consequence: a job whose worker
  keeps dying before reporting is re-delivered indefinitely — bounding that is future work.
