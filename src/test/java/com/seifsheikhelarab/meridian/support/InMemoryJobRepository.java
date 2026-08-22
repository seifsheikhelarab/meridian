package com.seifsheikhelarab.meridian.support;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.seifsheikhelarab.meridian.common.JobHandler;
import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.common.model.JobStatus;
import com.seifsheikhelarab.meridian.coordinator.db.JobRepository;

public class InMemoryJobRepository implements JobRepository {

    private static final int DEFAULT_MAX_RETRIES = 3;

    private final Map<UUID, Job> jobs = new LinkedHashMap<>();
    private final Map<UUID, Instant> claimedAt = new HashMap<>();
    private final Map<UUID, UUID> workerOf = new HashMap<>();
    public final List<Job> completed = new ArrayList<>();

    public void seed(Job job) {
        jobs.put(job.id(), job);
    }

    @Override
    public void save(Job job) {
        jobs.put(job.id(), job);
    }

    @Override
    public Optional<Job> findById(UUID id) {
        return Optional.ofNullable(jobs.get(id));
    }

    @Override
    public List<Job> findAll() {
        return new ArrayList<>(jobs.values());
    }

    @Override
    public List<Job> claimDue(Instant now, int limit) {
        var due = jobs.values().stream()
            .filter(j -> j.status() == JobStatus.SCHEDULED)
            .filter(j -> j.attempt() == 0
                ? (j.runAt() == null || !j.runAt().isAfter(now))
                : (j.nextAttemptAt() != null && !j.nextAttemptAt().isAfter(now)))
            .limit(limit)
            .toList();
        var claimed = new ArrayList<Job>();
        for (var job : due) {
            var key = job.occurrenceKey() != null ? job.occurrenceKey() : UUID.randomUUID();
            var updated = with(job, JobStatus.CLAIMED, job.attempt(), job.nextAttemptAt(), key);
            jobs.put(job.id(), updated);
            claimedAt.put(job.id(), now);
            claimed.add(updated);
        }
        return claimed;
    }

    @Override
    public void recordDelivery(UUID jobId, UUID workerId) {
        workerOf.put(jobId, workerId);
    }

    @Override
    public int reclaimStuckClaims(Instant cutoff, int limit, java.util.Collection<UUID> liveWorkers) {
        var candidates = jobs.values().stream()
            .filter(j -> j.status() == JobStatus.CLAIMED)
            .filter(j -> {
                var at = claimedAt.get(j.id());
                if (at == null || !at.isBefore(cutoff)) {
                    return false;
                }
                var worker = workerOf.get(j.id());
                return worker == null || !liveWorkers.contains(worker);
            })
            .limit(limit)
            .toList();
        for (var job : candidates) {
            jobs.put(job.id(), with(job, JobStatus.SCHEDULED, job.attempt(), job.nextAttemptAt(), job.occurrenceKey()));
            claimedAt.remove(job.id());
            workerOf.remove(job.id());
        }
        return candidates.size();
    }

    @Override
    public void recordCompletion(Job job, JobHandler.Result result, Instant startedAt) {
        completed.add(job);
        claimedAt.remove(job.id());
        var attempt = job.attempt() + 1;
        if (result.success()) {
            jobs.put(job.id(), with(job, JobStatus.COMPLETED, attempt, null, job.occurrenceKey()));
            return;
        }
        var max = job.maxRetries() != null ? job.maxRetries() : DEFAULT_MAX_RETRIES;
        if (attempt >= max) {
            jobs.put(job.id(), with(job, JobStatus.DEAD_LETTER, attempt, null, job.occurrenceKey()));
        } else {
            jobs.put(job.id(), with(job, JobStatus.SCHEDULED, attempt, startedAt.plusSeconds(1), job.occurrenceKey()));
        }
    }

    @Override
    public boolean requeueDeadLettered(UUID jobId) {
        var job = jobs.get(jobId);
        if (job == null || job.status() != JobStatus.DEAD_LETTER) {
            return false;
        }
        jobs.put(jobId, with(job, JobStatus.SCHEDULED, job.attempt(), null, job.occurrenceKey()));
        claimedAt.remove(jobId);
        workerOf.remove(jobId);
        return true;
    }

    private static Job with(Job job, JobStatus status, int attempt, Instant nextAttemptAt, UUID occurrenceKey) {
        return new Job(job.id(), job.jobType(), job.payload(), job.cronExpr(),
            job.runAt(), status, job.createdAt(), job.maxRetries(), attempt, nextAttemptAt, occurrenceKey);
    }
}
