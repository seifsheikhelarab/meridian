package com.seifsheikhelarab.meridian.coordinator.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.seifsheikhelarab.meridian.common.JobHandler;
import com.seifsheikhelarab.meridian.common.WorkerIdentity;
import com.seifsheikhelarab.meridian.common.model.ExecutionStatus;
import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.common.model.JobExecution;
import com.seifsheikhelarab.meridian.common.model.JobStatus;
import com.seifsheikhelarab.meridian.common.model.JobType;

@SpringBootTest
@Testcontainers
@TestPropertySource(properties = {
    "meridian.scan.interval=999999999",
    "meridian.election.interval=999999999",
    "meridian.heartbeat.interval=999999999"
})
@SuppressWarnings("resource")
class JdbcJobRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-08-09T10:00:00Z");

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17")
        .withDatabaseName("meridian")
        .withUsername("meridian")
        .withPassword("meridian");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
        .withExposedPorts(6379);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
        r.add("spring.data.redis.host", redis::getHost);
        r.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @Autowired
    JobRepository jobs;

    @Autowired
    NamedParameterJdbcTemplate jdbc;

    @Autowired
    WorkerIdentity identity;

    @BeforeEach
    void cleanUp() {
        jdbc.getJdbcTemplate().execute("TRUNCATE job_executions, jobs");
    }

    @Test
    @DisplayName("Claim returns only due jobs, marks them CLAIMED, and never claims twice")
    void claimDueReturnsOnlyDueJobs() {
        var due = newJob(NOW.minusSeconds(1));
        var notDue = newJob(NOW.plusSeconds(60));
        jobs.save(due);
        jobs.save(notDue);

        var first = jobs.claimDue(NOW, 10);
        var second = jobs.claimDue(NOW, 10);

        assertThat(first).extracting(job -> job.id()).containsExactly(due.id());
        assertThat(jobs.findById(due.id()).orElseThrow().status()).isEqualTo(JobStatus.CLAIMED);
        assertThat(jobs.findById(notDue.id()).orElseThrow().status()).isEqualTo(JobStatus.SCHEDULED);
        assertThat(second).isEmpty();
    }

    @Test
    @DisplayName("Concurrent claims never hand out the same job twice")
    void claimDueIsAtomicUnderConcurrency() throws Exception {
        for (int i = 0; i < 20; i++) {
            jobs.save(newJob(NOW.minusSeconds(1)));
        }

        var pool = Executors.newFixedThreadPool(2);
        try {
            var latch = new CountDownLatch(1);
            var results = new java.util.concurrent.ConcurrentLinkedQueue<List<Job>>();
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int t = 0; t < 2; t++) {
                tasks.add(pool.submit(() -> {
                    latch.await();
                    results.add(jobs.claimDue(NOW, 10));
                    return null;
                }));
            }
            latch.countDown();
            for (var task : tasks) {
                task.get();
            }

            var claimed = results.stream().flatMap(list -> list.stream()).toList();
            assertThat(claimed).hasSize(20);
            assertThat(claimed.stream().map(job -> job.id()).distinct()).hasSize(20);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("recordCompletion writes the execution row and flips the job to COMPLETED in one transaction")
    void recordCompletionWritesExecutionAndFlipsStatus() {
        var job = newJob(NOW.minusSeconds(1));
        jobs.save(job);
        var claimed = jobs.claimDue(NOW, 10).getFirst();

        jobs.recordCompletion(claimed, new JobHandler.Result(true, null), NOW.minusSeconds(1));

        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.COMPLETED);
        var executions = executions(job.id());
        assertThat(executions).hasSize(1);
        var execution = executions.getFirst();
        assertThat(execution.status()).isEqualTo(ExecutionStatus.COMPLETED);
        assertThat(execution.workerId()).isEqualTo(identity.getId());
        assertThat(execution.attempt()).isEqualTo(1);
        assertThat(execution.startedAt()).isEqualTo(NOW.minusSeconds(1));
        assertThat(execution.finishedAt()).isNotNull();
        assertThat(execution.errorMessage()).isNull();
    }

    @Test
    @DisplayName("A failed execution schedules a retry with next_attempt_at (ADR-0003)")
    void recordCompletionSchedulesRetryOnFailure() {
        var job = newJob(NOW.minusSeconds(1));
        jobs.save(job);
        var claimed = jobs.claimDue(NOW, 10).getFirst();

        jobs.recordCompletion(claimed, new JobHandler.Result(false, "boom"), NOW.minusSeconds(1));

        var after = jobs.findById(job.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(JobStatus.SCHEDULED);
        assertThat(after.attempt()).isEqualTo(1);
        assertThat(after.nextAttemptAt()).isNotNull();
        var execution = executions(job.id()).getFirst();
        assertThat(execution.status()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(execution.errorMessage()).isEqualTo("boom");
    }

    @Test
    @DisplayName("A failed execution that exhausts the retry budget is dead-lettered")
    void recordCompletionDeadLettersWhenExhausted() {
        var job = newJob(NOW.minusSeconds(1), 1);
        jobs.save(job);
        var claimed = jobs.claimDue(NOW, 10).getFirst();

        jobs.recordCompletion(claimed, new JobHandler.Result(false, "boom"), NOW.minusSeconds(1));

        var after = jobs.findById(job.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(JobStatus.DEAD_LETTER);
        assertThat(after.nextAttemptAt()).isNull();
        var execution = executions(job.id()).getFirst();
        assertThat(execution.status()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(execution.errorMessage()).isEqualTo("boom");
    }

    @Test
    @DisplayName("A retried job is claimed again once its next_attempt_at is due")
    void claimDuePicksUpRetriedJobs() {
        var job = newJob(NOW.minusSeconds(1));
        jobs.save(job);
        var claimed = jobs.claimDue(NOW, 10).getFirst();
        jobs.recordCompletion(claimed, new JobHandler.Result(false, "boom"), NOW.minusSeconds(1));

        var nextAttemptAt = jobs.findById(job.id()).orElseThrow().nextAttemptAt();
        var reclaimed = jobs.claimDue(nextAttemptAt, 10);

        assertThat(reclaimed).extracting(j -> j.id()).containsExactly(job.id());
        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.CLAIMED);
    }

    @Test
    @DisplayName("An occurrence key is assigned on the first claim and reused across retries (ADR-0001)")
    void occurrenceKeyIsAssignedOnceAndReusedOnRetry() {
        var job = newJob(NOW.minusSeconds(1));
        jobs.save(job);
        var claimed = jobs.claimDue(NOW, 10).getFirst();

        var key = claimed.occurrenceKey();
        assertThat(key).isNotNull();

        jobs.recordCompletion(claimed, new JobHandler.Result(false, "boom"), NOW.minusSeconds(1));
        var retried = jobs.claimDue(jobs.findById(job.id()).orElseThrow().nextAttemptAt(), 10).getFirst();

        assertThat(retried.occurrenceKey()).isEqualTo(key);
        assertThat(executions(job.id())).allSatisfy(e -> assertThat(e.occurrenceKey()).isEqualTo(key));
    }

    @Test
    @DisplayName("The reaper reclaims only claims older than the cutoff (ADR-0005)")
    void reclaimStuckClaimsReclaimsOnlyExpiredClaims() {
        var stale = newJob(NOW.minusSeconds(1));
        var fresh = newJob(NOW.minusSeconds(1));
        jobs.save(stale);
        jobs.save(fresh);
        jobs.claimDue(NOW, 10);
        // Backdate only the stale job's claim beyond the lease.
        jdbc.getJdbcTemplate().update("UPDATE jobs SET claimed_at = ? WHERE id = ?",
            Timestamp.from(NOW.minusSeconds(120)), stale.id());

        var reclaimed = jobs.reclaimStuckClaims(NOW.minusSeconds(60), 10, List.of());

        assertThat(reclaimed).isEqualTo(1);
        assertThat(jobs.findById(stale.id()).orElseThrow().status()).isEqualTo(JobStatus.SCHEDULED);
        assertThat(jobs.findById(fresh.id()).orElseThrow().status()).isEqualTo(JobStatus.CLAIMED);
    }

    @Test
    @DisplayName("The reaper skips stale claims whose worker is still heartbeating (ADR-0005)")
    void reclaimSkipsClaimsHeldByLiveWorkers() {
        var job = newJob(NOW.minusSeconds(1));
        jobs.save(job);
        jobs.claimDue(NOW, 10).getFirst();
        jobs.recordDelivery(job.id(), identity.getId());
        jdbc.getJdbcTemplate().update("UPDATE jobs SET claimed_at = ? WHERE id = ?",
            Timestamp.from(NOW.minusSeconds(120)), job.id());

        // Worker still alive: the stale claim is left alone.
        assertThat(jobs.reclaimStuckClaims(NOW.minusSeconds(60), 10, List.of(identity.getId()))).isZero();
        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.CLAIMED);

        // Worker gone (empty fleet): now reclaimed.
        assertThat(jobs.reclaimStuckClaims(NOW.minusSeconds(60), 10, List.of())).isEqualTo(1);
        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.SCHEDULED);
    }

    @Test
    @DisplayName("A reclaimed job keeps its occurrence key and is re-claimable (ADR-0005 + ADR-0001)")
    void reclaimedJobKeepsOccurrenceKeyAndIsReclaimable() {
        var job = newJob(NOW.minusSeconds(1));
        jobs.save(job);
        var claimed = jobs.claimDue(NOW, 10).getFirst();
        var key = claimed.occurrenceKey();
        jdbc.getJdbcTemplate().update("UPDATE jobs SET claimed_at = ? WHERE id = ?",
            Timestamp.from(NOW.minusSeconds(120)), job.id());

        var reclaimed = jobs.reclaimStuckClaims(NOW.minusSeconds(60), 10, List.of());

        assertThat(reclaimed).isEqualTo(1);
        var after = jobs.findById(job.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(JobStatus.SCHEDULED);
        var reClaimed = jobs.claimDue(NOW, 10).getFirst();
        assertThat(reClaimed.status()).isEqualTo(JobStatus.CLAIMED);
        assertThat(reClaimed.occurrenceKey()).isEqualTo(key);
    }

    @Test
    @DisplayName("recordCompletion clears the claim, so completed jobs are never reclaimed")
    void recordCompletionClearsTheClaim() {
        var job = newJob(NOW.minusSeconds(1));
        jobs.save(job);
        var claimed = jobs.claimDue(NOW, 10).getFirst();
        jobs.recordCompletion(claimed, new JobHandler.Result(true, null), NOW.minusSeconds(1));

        // A far-future cutoff would reclaim any stale claim; the cleared claimed_at makes this a no-op.
        assertThat(jobs.reclaimStuckClaims(NOW.plusSeconds(3600), 10, List.of())).isZero();
        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.COMPLETED);
    }

    private List<JobExecution> executions(UUID jobId) {
        return jdbc.query("""
            SELECT id, job_id, worker_id, attempt, started_at, finished_at, status, error_message, occurrence_key
            FROM job_executions WHERE job_id = :jobId
            """,
            new MapSqlParameterSource("jobId", jobId),
            (rs, rowNum) -> new JobExecution(
                rs.getObject("id", UUID.class),
                rs.getObject("job_id", UUID.class),
                rs.getObject("worker_id", UUID.class),
                rs.getInt("attempt"),
                toInstant(rs.getTimestamp("started_at")),
                toInstant(rs.getTimestamp("finished_at")),
                ExecutionStatus.valueOf(rs.getString("status")),
                rs.getString("error_message"),
                rs.getObject("occurrence_key", UUID.class)));
    }

    private static Instant toInstant(Timestamp ts) {
        return ts != null ? ts.toInstant() : null;
    }

    @Test
    @DisplayName("requeueDeadLettered flips only DEAD_LETTER to SCHEDULED and clears claim fields")
    void requeueFlipsOnlyDeadLettered() {
        var dead = newJob(NOW.minusSeconds(1), 1);
        jobs.save(dead);
        var claimedDead = jobs.claimDue(NOW, 10).getFirst();
        jobs.recordCompletion(claimedDead, new JobHandler.Result(false, "boom"), NOW.minusSeconds(1));

        var scheduled = newJob(NOW.minusSeconds(1));
        jobs.save(scheduled);

        assertThat(jobs.requeueDeadLettered(dead.id())).isTrue();
        var requeued = jobs.findById(dead.id()).orElseThrow();
        assertThat(requeued.status()).isEqualTo(JobStatus.SCHEDULED);
        assertThat(requeued.nextAttemptAt()).isNull();

        // Non-DEAD_LETTER is refused — a requeued job can't be double-scheduled by an operator retry.
        assertThat(jobs.requeueDeadLettered(scheduled.id())).isFalse();
        assertThat(jobs.requeueDeadLettered(UUID.randomUUID())).isFalse();
    }

    private static Job newJob(Instant runAt) {
        return newJob(runAt, 3);
    }

    private static Job newJob(Instant runAt, int maxRetries) {
        return new Job(UUID.randomUUID(), JobType.ONE_SHOT, "{}", null,
            runAt, JobStatus.SCHEDULED, NOW.minusSeconds(60), maxRetries, 0, null, null);
    }
}
