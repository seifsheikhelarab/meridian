package com.seifsheikhelarab.meridian.coordinator.reaping;

import java.time.Clock;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.seifsheikhelarab.meridian.coordinator.db.JobRepository;
import com.seifsheikhelarab.meridian.coordinator.scanning.ScanScheduler;

/**
 * Reclaims jobs stuck in CLAIMED (ADR-0005): a claim is a lease. If the worker never reports a
 * completion within the lease TTL ({@code meridian.lease.ttl}), the job is flipped back to
 * SCHEDULED so the next scan pass re-delivers it. Reclaim preserves the occurrence key (ADR-0001)
 * and never consumes the retry budget — only {@code recordCompletion} does, on real outcomes.
 *
 * <p>Runs inside the leader's scan pass (see {@link ScanScheduler}), so it is leader-gated and
 * shares the scan's cadence and its test-disabling interval override.
 */
public class ClaimedJobReaper {

    private static final Logger log = LoggerFactory.getLogger(ClaimedJobReaper.class);
    private static final int BATCH_SIZE = 100;

    private final JobRepository jobs;
    private final Clock clock;
    private final Duration leaseTtl;

    public ClaimedJobReaper(JobRepository jobs, Clock clock, Duration leaseTtl) {
        this.jobs = jobs;
        this.clock = clock;
        this.leaseTtl = leaseTtl;
    }

    /** Reclaims every claim older than the lease TTL; returns how many jobs were reclaimed. */
    public int reap() {
        var cutoff = clock.instant().minus(leaseTtl);
        var reclaimed = jobs.reclaimStuckClaims(cutoff, BATCH_SIZE);
        if (reclaimed > 0) {
            log.info("Reaper: reclaimed {} claim(s) older than lease {} (cutoff {})", reclaimed, leaseTtl, cutoff);
        }
        return reclaimed;
    }
}
