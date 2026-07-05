package com.seifsheikhelarab.meridian.coordinator.scanning;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.seifsheikhelarab.meridian.common.JobHandler;
import com.seifsheikhelarab.meridian.common.model.ExecutionStatus;
import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.common.model.JobExecution;
import com.seifsheikhelarab.meridian.common.model.JobStatus;
import com.seifsheikhelarab.meridian.coordinator.db.JobRepository;

@Component
@ConditionalOnProperty(name = "meridian.jdbc.enabled", havingValue = "true", matchIfMissing = true)
public class ScanningEngine {

    private static final Logger log = LoggerFactory.getLogger(ScanningEngine.class);
    private static final int BATCH_SIZE = 10;

    private final JobRepository jobs;
    private final JobHandler handler;
    private final Clock clock;

    public ScanningEngine(JobRepository jobs, JobHandler handler, Clock clock) {
        this.jobs = jobs;
        this.handler = handler;
        this.clock = clock;
    }

    public TickResult tick() {
        var now = clock.instant();
        var due = jobs.findDueJobs(now, BATCH_SIZE);
        int executed = 0, failures = 0;

        for (var job : due) {
            executed++;
            if (!executeJob(job, now)) failures++;
        }

        if (executed > 0) {
            log.info("Tick: {} scanned, {} executed, {} failures", due.size(), executed, failures);
        }
        return new TickResult(executed, failures);
    }

    private boolean executeJob(Job job, Instant now) {
        var result = handler.execute(job);
        var finishedAt = clock.instant();
        var execution = new JobExecution(UUID.randomUUID(), job.id(), null, 1,
            now, finishedAt, result.success() ? ExecutionStatus.COMPLETED : ExecutionStatus.FAILED,
            result.errorMessage());
        jobs.saveExecution(execution);
        jobs.updateStatus(job.id(), result.success() ? JobStatus.COMPLETED : JobStatus.FAILED);
        return result.success();
    }

    record TickResult(int executed, int failures) {}
}
