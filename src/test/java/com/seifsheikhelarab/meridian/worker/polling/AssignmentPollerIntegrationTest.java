package com.seifsheikhelarab.meridian.worker.polling;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.ObjectMapper;
import com.seifsheikhelarab.meridian.common.Assignment;
import com.seifsheikhelarab.meridian.common.JobHandler;
import com.seifsheikhelarab.meridian.common.RedisAssignmentSink;
import com.seifsheikhelarab.meridian.common.WorkerIdentity;
import com.seifsheikhelarab.meridian.common.model.ExecutionStatus;
import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.common.model.JobExecution;
import com.seifsheikhelarab.meridian.common.model.JobStatus;
import com.seifsheikhelarab.meridian.common.model.JobType;
import com.seifsheikhelarab.meridian.coordinator.db.JobRepository;
import com.seifsheikhelarab.meridian.worker.reporting.CompletionReporter;

/**
 * End-to-end Phase 4 flow against a real web server: RedisAssignmentSink pushes an assignment to
 * assigned:{workerId}, the poller BLPOPs it and executes via a JobHandler, the CompletionReporter
 * POSTs the result to the coordinator's REST endpoint, and the coordinator records the execution
 * row and status transition in Postgres.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@TestPropertySource(properties = {
    // initialDelayString is bound to each interval, so these huge values fully disable the
    // scheduled scan, election, heartbeat, and poller — the tests drive the poller manually.
    "meridian.scan.interval=999999999",
    "meridian.election.interval=999999999",
    "meridian.heartbeat.interval=999999999",
    "meridian.worker.poll-interval-ms=999999999",
    // P1: the coordinator under test requires the bearer token, so these flows also prove the
    // CompletionReporter authenticates its completion reports.
    "meridian.api.token=test-token-123"
})
@SuppressWarnings("resource")
class AssignmentPollerIntegrationTest {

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

    @LocalServerPort
    int port;

    @Autowired
    StringRedisTemplate redisTemplate;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    WorkerIdentity identity;

    @Autowired
    JobRepository jobs;

    @Autowired
    NamedParameterJdbcTemplate jdbc;

    @Autowired
    Clock clock;

    @BeforeEach
    void cleanUp() {
        jdbc.getJdbcTemplate().execute("TRUNCATE job_executions, jobs");
        redisTemplate.delete(redisTemplate.keys(RedisAssignmentSink.KEY_PREFIX + "*"));
    }

    @Test
    @DisplayName("Deliver -> BLPOP -> execute -> HTTP report -> execution row + COMPLETED")
    void deliverExecuteReportCompleteFlow() {
        var job = saveAndClaim();
        var handler = new FixedHandler(new JobHandler.Result(true, null));
        var poller = poller(handler);

        new RedisAssignmentSink(redisTemplate, mapper).deliver(new Assignment(job, identity.getId(), job.occurrenceKey()));
        poller.poll();

        assertThat(handler.executed).containsExactly(job.id());
        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.COMPLETED);
        var execution = executions(job.id()).getFirst();
        assertThat(execution.status()).isEqualTo(ExecutionStatus.COMPLETED);
        assertThat(execution.workerId()).isEqualTo(identity.getId());
        assertThat(execution.attempt()).isEqualTo(1);
        assertThat(execution.occurrenceKey()).isEqualTo(job.occurrenceKey());
        assertThat(redisTemplate.opsForList().size(RedisAssignmentSink.KEY_PREFIX + identity.getId())).isZero();
    }

    @Test
    @DisplayName("A failed execution is reported and the coordinator schedules a retry")
    void failedExecutionSchedulesRetry() {
        var job = saveAndClaim();
        var handler = new FixedHandler(new JobHandler.Result(false, "boom"));
        var poller = poller(handler);

        new RedisAssignmentSink(redisTemplate, mapper).deliver(new Assignment(job, identity.getId(), job.occurrenceKey()));
        poller.poll();

        assertThat(handler.executed).containsExactly(job.id());
        var after = jobs.findById(job.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(JobStatus.SCHEDULED);
        assertThat(after.attempt()).isEqualTo(1);
        assertThat(after.nextAttemptAt()).isNotNull();
        var execution = executions(job.id()).getFirst();
        assertThat(execution.status()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(execution.errorMessage()).isEqualTo("boom");
    }

    @Test
    @DisplayName("A re-delivered assignment with the same occurrence key is deduplicated (ADR-0001)")
    void redeliveredAssignmentIsDeduplicated() {
        var job = saveAndClaim();
        var handler = new FixedHandler(new JobHandler.Result(true, null));
        var poller = poller(handler);
        var sink = new RedisAssignmentSink(redisTemplate, mapper);
        var assignment = new Assignment(job, identity.getId(), job.occurrenceKey());

        sink.deliver(assignment);
        poller.poll();
        sink.deliver(assignment);
        poller.poll();

        assertThat(handler.executed).containsExactly(job.id());
        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.COMPLETED);
        assertThat(executions(job.id())).hasSize(1);
    }

    @Test
    @DisplayName("A report to a dead coordinator fails over to the next candidate (P3)")
    void reportFailsOverToNextCoordinator() {
        var job = saveAndClaim();
        var handler = new FixedHandler(new JobHandler.Result(true, null));
        // First candidate is a dead port; the reporter must land on the live one.
        var poller = new AssignmentPoller(redisTemplate, mapper, identity, handler,
            new CompletionReporter("http://localhost:1/ ,http://localhost:" + port, "test-token-123"), clock);

        new RedisAssignmentSink(redisTemplate, mapper).deliver(new Assignment(job, identity.getId(), job.occurrenceKey()));
        poller.poll();

        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.COMPLETED);
    }

    private AssignmentPoller poller(JobHandler handler) {
        return new AssignmentPoller(redisTemplate, mapper, identity, handler,
            new CompletionReporter("http://localhost:" + port, "test-token-123"), clock);
    }

    private Job saveAndClaim() {
        // run_at is set in the future relative to the real clock so any concurrently running scan
        // (which claims with the real clock) can never steal the job; the test claims it explicitly
        // with the matching future instant. This makes the test immune to the coordinator scan.
        var claimNow = Instant.now().plusSeconds(60);
        var job = new Job(UUID.randomUUID(), JobType.ONE_SHOT, "{}", null,
            claimNow.minusSeconds(1), JobStatus.SCHEDULED, Instant.now(), 3, 0, null, null);
        jobs.save(job);
        var claimed = jobs.claimDue(claimNow, 10);
        if (claimed.isEmpty()) {
            var rows = jdbc.queryForList("""
                SELECT id, status, attempt, run_at, next_attempt_at, occurrence_key
                FROM jobs ORDER BY created_at
                """, new MapSqlParameterSource());
            throw new AssertionError("claimDue(" + claimNow + ") returned empty for saved job " + job.id()
                + "; jobs table: " + rows);
        }
        return claimed.getFirst();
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
                rs.getTimestamp("started_at") != null ? rs.getTimestamp("started_at").toInstant() : null,
                rs.getTimestamp("finished_at") != null ? rs.getTimestamp("finished_at").toInstant() : null,
                ExecutionStatus.valueOf(rs.getString("status")),
                rs.getString("error_message"),
                rs.getObject("occurrence_key", UUID.class)));
    }

    private static class FixedHandler implements JobHandler {

        final List<UUID> executed = new ArrayList<>();
        private final Result result;

        FixedHandler(Result result) {
            this.result = result;
        }

        @Override
        public Result execute(Job job) {
            executed.add(job.id());
            return result;
        }
    }
}
