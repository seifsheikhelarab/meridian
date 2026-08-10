package com.seifsheikhelarab.meridian.coordinator.reaping;

import java.time.Clock;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.seifsheikhelarab.meridian.coordinator.db.JobRepository;
import com.seifsheikhelarab.meridian.coordinator.scanning.ScanScheduler;
import com.seifsheikhelarab.meridian.coordinator.workers.WorkerRegistry;

/**
 * Reclaims claims held by dead workers (ADR-0005): a claim is a lease on the worker it was
 * delivered to ({@code jobs.worker_id}, stamped by the coordinator after a successful enqueue).
 * If that worker never reports a completion within the lease TTL ({@code meridian.lease.ttl})
 * AND has stopped heartbeating, the job is flipped back to SCHEDULED so the next scan pass
 * re-delivers it. A claim held by a live worker is never reclaimed, no matter how old — a
 * backlogged queue is not a dead worker, and reclaiming it would double-execute the job. Reclaim
 * preserves the occurrence key (ADR-0001) and never consumes the retry budget — only
 * {@code recordCompletion} does, on real outcomes.
 *
 * <p>Runs inside the leader's scan pass (see {@link ScanScheduler}), so it is leader-gated and
 * shares the scan's cadence and its test-disabling interval override.
 */
public class ClaimedJobReaper {

    private static final Logger log = LoggerFactory.getLogger(ClaimedJobReaper.class);
    private static final int BATCH_SIZE = 100;

    private final JobRepository jobs;
    private final WorkerRegistry workers;
    private final Clock clock;
    private final Duration leaseTtl;

    public ClaimedJobReaper(JobRepository jobs, WorkerRegistry workers, Clock clock, Duration leaseTtl) {
        this.jobs = jobs;
        this.workers = workers;
        this.clock = clock;
        this.leaseTtl = leaseTtl;
    }

    /** Reclaims every claim older than the lease TTL whose worker is no longer heartbeating. */
    public int reap() {
        var cutoff = clock.instant().minus(leaseTtl);
        var reclaimed = jobs.reclaimStuckClaims(cutoff, BATCH_SIZE, workers.liveWorkers());
        if (reclaimed > 0) {
            log.info("Reaper: reclaimed {} claim(s) older than lease {} (cutoff {})", reclaimed, leaseTtl, cutoff);
        }
        return reclaimed;
    }
}
