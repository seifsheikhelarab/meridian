package com.seifsheikhelarab.meridian.coordinator.scanning;

import java.time.Clock;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.seifsheikhelarab.meridian.common.Assignment;
import com.seifsheikhelarab.meridian.common.AssignmentSink;
import com.seifsheikhelarab.meridian.common.JobHandler;
import com.seifsheikhelarab.meridian.common.WorkerIdentity;
import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.coordinator.db.JobRepository;

public class ScanningEngine {

    private static final Logger log = LoggerFactory.getLogger(ScanningEngine.class);
    private static final int BATCH_SIZE = 10;

    private final JobRepository jobs;
    private final AssignmentSink sink;
    private final WorkerIdentity identity;
    private final Clock clock;

    public ScanningEngine(JobRepository jobs, AssignmentSink sink, WorkerIdentity identity, Clock clock) {
        this.jobs = jobs;
        this.sink = sink;
        this.identity = identity;
        this.clock = clock;
    }

    public TickResult tick() {
        var now = clock.instant();
        var due = jobs.claimDue(now, BATCH_SIZE);
        int executed = 0, failures = 0;

        for (var job : due) {
            executed++;
            if (!executeJob(job, now)) failures++;
        }

        if (executed > 0) {
            log.info("Tick: {} claimed, {} delivered, {} failures", due.size(), executed, failures);
        }
        return new TickResult(executed, failures);
    }

    private boolean executeJob(Job job, Instant startedAt) {
        var assignment = new Assignment(job, identity.getId(), job.occurrenceKey());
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
        }
        return result.success();
    }

    record TickResult(int executed, int failures) {}
}
