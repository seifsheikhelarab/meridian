package com.seifsheikhelarab.meridian.coordinator.scanning;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.seifsheikhelarab.meridian.common.Assignment;
import com.seifsheikhelarab.meridian.common.AssignmentSink;
import com.seifsheikhelarab.meridian.common.JobHandler;
import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.coordinator.db.JobRepository;
import com.seifsheikhelarab.meridian.coordinator.workers.WorkerRegistry;

public class ScanningEngine {

    private static final Logger log = LoggerFactory.getLogger(ScanningEngine.class);
    private static final int BATCH_SIZE = 10;

    private final JobRepository jobs;
    private final AssignmentSink sink;
    private final WorkerRegistry workers;
    private final Clock clock;

    /** Round-robin cursor over the live-worker list (Phase 4). Best-effort fair: a new leader restarts it. */
    private final AtomicInteger rrCursor = new AtomicInteger();

    /** Whether the previous tick saw an empty fleet — to log that condition once, not every 5s. */
    private boolean fleetDown = false;

    public ScanningEngine(JobRepository jobs, AssignmentSink sink, WorkerRegistry workers, Clock clock) {
        this.jobs = jobs;
        this.sink = sink;
        this.workers = workers;
        this.clock = clock;
    }

    public TickResult tick() {
        var now = clock.instant();
        var live = workers.liveWorkers();
        if (live.isEmpty()) {
            // No worker can take work: don't claim — a claim with no delivery target would just sit
            // CLAIMED until the reaper reclaimed it (ADR-0005). Next tick re-checks the fleet.
            if (!fleetDown) {
                fleetDown = true;
                log.warn("No live workers (no heartbeat keys); skipping scans until one appears");
            }
            return new TickResult(0, 0);
        }
        if (fleetDown) {
            fleetDown = false;
            log.info("Live workers detected ({}); resuming scans", live.size());
        }
        var due = jobs.claimDue(now, BATCH_SIZE);
        int executed = 0, failures = 0;

        for (var job : due) {
            var worker = live.get(Math.floorMod(rrCursor.getAndIncrement(), live.size()));
            executed++;
            if (!executeJob(job, worker, now)) failures++;
        }

        if (executed > 0) {
            log.info("Tick: {} claimed, {} delivered, {} failures", due.size(), executed, failures);
        }
        return new TickResult(executed, failures);
    }

    private boolean executeJob(Job job, UUID workerId, Instant startedAt) {
        var assignment = new Assignment(job, workerId, job.occurrenceKey());
        JobHandler.Result result;
        try {
            result = sink.deliver(assignment);
        } catch (Exception e) {
            log.error("Delivery of job {} threw", job.id(), e);
            result = new JobHandler.Result(false, e.getMessage());
        }
        if (sink.isInProcess() || !result.success()) {
            // In-process: deliver returned the execution result. Cross-process: deliver only
            // enqueues, so a failed enqueue is recorded to schedule a retry; a successful enqueue
            // leaves the job CLAIMED until the worker reports its completion (ADR-0004).
            jobs.recordCompletion(job, result, startedAt);
        } else {
            // Record who holds the claim so the reaper reclaims it only if THAT worker dies
            // (ADR-0005) — a job queued on a live-but-busy worker must not be reclaimed.
            jobs.recordDelivery(job.id(), workerId);
        }
        return result.success();
    }

    record TickResult(int executed, int failures) {}
}
