package com.seifsheikhelarab.meridian.coordinator.db;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.seifsheikhelarab.meridian.common.JobHandler;
import com.seifsheikhelarab.meridian.common.model.Job;

public interface JobRepository {

    void save(Job job);

    Optional<Job> findById(UUID id);

    List<Job> findAll();

    List<Job> claimDue(Instant now, int limit);

    /**
     * Reclaims claims older than {@code cutoff}: flips CLAIMED → SCHEDULED so the next scan
     * re-delivers them. Preserves the occurrence key and never touches the retry budget (ADR-0005).
     *
     * @return the number of jobs reclaimed
     */
    int reclaimStuckClaims(Instant cutoff, int limit);

    void recordCompletion(Job job, JobHandler.Result result, Instant startedAt);
}
