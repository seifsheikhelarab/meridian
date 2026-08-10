-- Claim ownership (reaper liveness, ADR-0005): worker_id records which worker a CLAIMED job was
-- delivered to (stamped by the coordinator after a successful cross-process enqueue, cleared on
-- reclaim). The reaper reclaims a stale claim only when its worker has stopped heartbeating —
-- a job waiting in a live worker's queue must never be reclaimed and re-delivered (that would
-- double-execute it). Rows claimed before this migration have NULL worker_id and are treated as
-- unknown-worker claims (reclaimed once stale, conservatively).
ALTER TABLE jobs ADD COLUMN worker_id UUID;
