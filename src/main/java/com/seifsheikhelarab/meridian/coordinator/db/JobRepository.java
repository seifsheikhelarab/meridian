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
     * Records which worker a CLAIMED job was delivered to (ADR-0005), so the reaper can tell a
     * dead worker from a busy one. Only meaningful for cross-process delivery.
     */
    void recordDelivery(UUID jobId, UUID workerId);

    /**
     * Reclaims claims older than {@code cutoff} whose worker is not among {@code liveWorkers}
     * (or is unknown): flips CLAIMED → SCHEDULED so the next scan re-delivers them. A claim held
     * by a live worker is never reclaimed, no matter how old — a backlogged queue is not a dead
     * worker. Preserves the occurrence key and never touches the retry budget (ADR-0005).
     *
     * @return the number of jobs reclaimed
     */
    int reclaimStuckClaims(Instant cutoff, int limit, java.util.Collection<UUID> liveWorkers);

    void recordCompletion(Job job, JobHandler.Result result, Instant startedAt);

    /**
     * Operator requeue (prod-readiness-plan.md P5): flips DEAD_LETTER → SCHEDULED and clears the
     * claim fields so the next scan re-delivers. Only DEAD_LETTER jobs are requeueable — a 409
     * from this method's caller guards everything else.
     *
     * @return true when the job was requeued; false when it wasn't DEAD_LETTER
     */
    boolean requeueDeadLettered(UUID jobId);
}
