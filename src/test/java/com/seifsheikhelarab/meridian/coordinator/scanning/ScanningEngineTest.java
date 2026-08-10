package com.seifsheikhelarab.meridian.coordinator.scanning;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.seifsheikhelarab.meridian.common.Assignment;
import com.seifsheikhelarab.meridian.common.AssignmentSink;
import com.seifsheikhelarab.meridian.common.JobHandler;
import com.seifsheikhelarab.meridian.common.WorkerIdentity;
import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.common.model.JobStatus;
import com.seifsheikhelarab.meridian.common.model.JobType;
import com.seifsheikhelarab.meridian.coordinator.workers.WorkerRegistry;
import com.seifsheikhelarab.meridian.support.InMemoryJobRepository;

class ScanningEngineTest {

    private static final Instant NOW = Instant.parse("2026-08-09T10:00:00Z");

    private InMemoryJobRepository jobs;
    private WorkerIdentity identity;
    private CapturingSink sink;

    @BeforeEach
    void setUp() {
        jobs = new InMemoryJobRepository();
        identity = new WorkerIdentity();
        sink = new CapturingSink();
    }

    @Test
    @DisplayName("Claims only due jobs, delivers them as assignments, and records completions")
    void claimsDueJobsAndRecordsCompletions() {
        var due = job(JobType.ONE_SHOT, NOW.minusSeconds(1));
        var notDue = job(JobType.ONE_SHOT, NOW.plusSeconds(60));
        jobs.seed(due);
        jobs.seed(notDue);

        var result = engine().tick();

        assertThat(result.executed()).isEqualTo(1);
        assertThat(result.failures()).isZero();
        assertThat(sink.assignments).hasSize(1);
        assertThat(sink.assignments.getFirst().job().id()).isEqualTo(due.id());
        assertThat(sink.assignments.getFirst().workerId()).isEqualTo(identity.getId());
        assertThat(sink.assignments.getFirst().occurrenceKey()).isNotNull();
        assertThat(jobs.findById(due.id()).orElseThrow().status()).isEqualTo(JobStatus.COMPLETED);
        assertThat(jobs.findById(notDue.id()).orElseThrow().status()).isEqualTo(JobStatus.SCHEDULED);
        assertThat(jobs.completed).extracting(job -> job.id()).containsExactly(due.id());
    }

    @Test
    @DisplayName("Counts failed executions as failures and schedules a retry (ADR-0003)")
    void countsFailedExecutionsAsFailures() {
        var due = job(JobType.ONE_SHOT, NOW.minusSeconds(1));
        jobs.seed(due);
        var engine = new ScanningEngine(jobs, new FailingSink(), new FixedRegistry(identity.getId()), clock());

        var result = engine.tick();

        assertThat(result.executed()).isEqualTo(1);
        assertThat(result.failures()).isEqualTo(1);
        var after = jobs.findById(due.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(JobStatus.SCHEDULED);
        assertThat(after.attempt()).isEqualTo(1);
        assertThat(after.nextAttemptAt()).isNotNull();
        assertThat(jobs.completed).extracting(job -> job.id()).containsExactly(due.id());
    }

    @Test
    @DisplayName("Round-robins assignments across all live workers, not just this process (Phase 4)")
    void roundRobinsAcrossLiveWorkers() {
        var w1 = UUID.randomUUID();
        var w2 = UUID.randomUUID();
        jobs.seed(job(JobType.ONE_SHOT, NOW.minusSeconds(1)));
        jobs.seed(job(JobType.ONE_SHOT, NOW.minusSeconds(1)));
        jobs.seed(job(JobType.ONE_SHOT, NOW.minusSeconds(1)));

        var engine = new ScanningEngine(jobs, sink, new FixedRegistry(w1, w2), clock());

        var result = engine.tick();

        assertThat(result.executed()).isEqualTo(3);
        assertThat(result.failures()).isZero();
        // The registry orders workers deterministically, so the first assignment goes to whichever
        // UUID sorts first, then alternates: w1, w2, w1.
        var sorted = List.of(w1, w2).stream().sorted().toList();
        assertThat(sink.assignments).extracting(assignment -> assignment.workerId())
            .containsExactly(sorted.get(0), sorted.get(1), sorted.get(0));
    }

    @Test
    @DisplayName("Skips the tick entirely when no worker is live (nothing claimed, nothing delivered)")
    void skipsTickWhenNoWorkersAreLive() {
        var due = job(JobType.ONE_SHOT, NOW.minusSeconds(1));
        jobs.seed(due);

        var engine = new ScanningEngine(jobs, sink, new FixedRegistry(), clock());

        var result = engine.tick();

        assertThat(result.executed()).isZero();
        assertThat(result.failures()).isZero();
        assertThat(sink.assignments).isEmpty();
        // Not even claimed: the job stays SCHEDULED and will be picked up once a worker appears.
        assertThat(jobs.findById(due.id()).orElseThrow().status()).isEqualTo(JobStatus.SCHEDULED);
    }

    @Test
    @DisplayName("A cross-process sink that fails to enqueue is recorded as a failure and retried (ADR-0004)")
    void crossProcessEnqueueFailureIsRecorded() {
        var due = job(JobType.ONE_SHOT, NOW.minusSeconds(1));
        jobs.seed(due);
        var engine = new ScanningEngine(jobs, new CrossProcessFailingSink(), new FixedRegistry(identity.getId()), clock());

        var result = engine.tick();

        assertThat(result.executed()).isEqualTo(1);
        assertThat(result.failures()).isEqualTo(1);
        var after = jobs.findById(due.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(JobStatus.SCHEDULED);
        assertThat(after.attempt()).isEqualTo(1);
        assertThat(after.nextAttemptAt()).isNotNull();
    }

    @Test
    @DisplayName("Does nothing when no jobs are due")
    void doesNothingWhenNothingIsDue() {
        jobs.seed(job(JobType.ONE_SHOT, NOW.plusSeconds(60)));

        var result = engine().tick();

        assertThat(result.executed()).isZero();
        assertThat(sink.assignments).isEmpty();
    }

    @Test
    @DisplayName("A handler that throws is recorded as a failure and scheduled for retry, never left CLAIMED")
    void recordsThrowingHandlerAsFailed() {
        var due = job(JobType.ONE_SHOT, NOW.minusSeconds(1));
        jobs.seed(due);
        var engine = new ScanningEngine(jobs, new ThrowingSink(), new FixedRegistry(identity.getId()), clock());

        var result = engine.tick();

        assertThat(result.executed()).isEqualTo(1);
        assertThat(result.failures()).isEqualTo(1);
        var after = jobs.findById(due.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(JobStatus.SCHEDULED);
        assertThat(after.nextAttemptAt()).isNotNull();
        assertThat(jobs.completed).extracting(job -> job.id()).containsExactly(due.id());
    }

    @Test
    @DisplayName("A job that exhausts its retries is dead-lettered")
    void deadLettersAfterExhaustingRetries() {
        var due = job(JobType.ONE_SHOT, NOW.minusSeconds(1), 1);
        jobs.seed(due);
        var engine = new ScanningEngine(jobs, new FailingSink(), new FixedRegistry(identity.getId()), clock());

        var result = engine.tick();

        assertThat(result.executed()).isEqualTo(1);
        assertThat(result.failures()).isEqualTo(1);
        assertThat(jobs.findById(due.id()).orElseThrow().status()).isEqualTo(JobStatus.DEAD_LETTER);
        assertThat(jobs.completed).extracting(job -> job.id()).containsExactly(due.id());
    }

    private ScanningEngine engine() {
        return new ScanningEngine(jobs, sink, new FixedRegistry(identity.getId()), clock());
    }

    private static class FixedRegistry implements WorkerRegistry {
        private final List<UUID> workers;

        FixedRegistry(UUID... workers) {
            // Same contract as RedisWorkerRegistry: deterministic (sorted) order.
            this.workers = List.of(workers).stream().sorted().toList();
        }

        @Override
        public List<UUID> liveWorkers() {
            return workers;
        }
    }

    private static Clock clock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    private static Job job(JobType type, Instant runAt) {
        return job(type, runAt, 3);
    }

    private static Job job(JobType type, Instant runAt, int maxRetries) {
        return new Job(UUID.randomUUID(), type, "{}", null, runAt,
            JobStatus.SCHEDULED, NOW, maxRetries, 0, null, null);
    }

    private static class CapturingSink implements AssignmentSink {
        final List<Assignment> assignments = new ArrayList<>();

        @Override
        public JobHandler.Result deliver(Assignment assignment) {
            assignments.add(assignment);
            return new JobHandler.Result(true, null);
        }

        @Override
        public boolean isInProcess() {
            return true;
        }
    }

    private static class FailingSink implements AssignmentSink {
        @Override
        public JobHandler.Result deliver(Assignment assignment) {
            return new JobHandler.Result(false, "handler failed");
        }

        @Override
        public boolean isInProcess() {
            return true;
        }
    }

    /** Cross-process (enqueues rather than executes): a failed enqueue must still be recorded. */
    private static class CrossProcessFailingSink implements AssignmentSink {
        @Override
        public JobHandler.Result deliver(Assignment assignment) {
            return new JobHandler.Result(false, "enqueue failed");
        }
    }

    private static class ThrowingSink implements AssignmentSink {
        @Override
        public JobHandler.Result deliver(Assignment assignment) {
            throw new RuntimeException("handler exploded");
        }

        @Override
        public boolean isInProcess() {
            return true;
        }
    }
}
