# Leader discovers live workers from heartbeats and round-robins assignments

Phase 4 needs the coordinator to assign each claimed job to a worker in the fleet, not always to
itself. The live fleet is read from Redis heartbeat keys (`heartbeat:{workerId}`): a key exists only
while its worker refreshes it (TTL 10s, refreshed every 3s), so key presence *is* liveness — no
separate registry, no deregistration protocol. The leader's scan loop takes a per-tick snapshot of
live workers and round-robins assignments across it (`ScanningEngine` cursor). `WorkerRegistry`
abstracts the source, mirroring the `AssignmentSink` split: `LocalWorkerRegistry` (this process only)
in local mode, `RedisWorkerRegistry` (heartbeat scan) in redis mode.

## Decisions

- **Heartbeat keys are the worker registry.** No new state to maintain, and TTL handles death with no
  stale-entry cleanup. Rejected: a `workers` table or a Redis set (extra write path, no benefit at
  this scale).
- **Leader-side round-robin over a per-tick snapshot.** One Redis read per scan tick regardless of
  batch size; the cursor is best-effort fair (a new leader restarts it — acceptable).
- **Empty fleet ⇒ skip the tick.** The scan does not claim when no worker can take work; a claim
  with no delivery target would just sit `CLAIMED` until the reaper reclaimed it (ADR-0005). Jobs
  stay `SCHEDULED` and are picked up once a worker appears.
- **The leader is in the rotation.** It heartbeats like any node and every node may execute
  (ADR-0002 is about the *coordinator role* not executing, not about the leader process). With a
  single node the fleet is `{leader}` and behavior matches Phase 3.

A worker that dies between the snapshot and delivery is handled downstream: the assignment lands on
an orphaned `assigned:{workerId}` list, the job stays `CLAIMED`, and the reaper (ADR-0005) reclaims
and re-delivers it.
