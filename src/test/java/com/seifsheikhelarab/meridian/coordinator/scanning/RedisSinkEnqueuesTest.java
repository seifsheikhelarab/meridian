package com.seifsheikhelarab.meridian.coordinator.scanning;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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
import com.seifsheikhelarab.meridian.common.RedisAssignmentSink;
import com.seifsheikhelarab.meridian.common.WorkerIdentity;
import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.common.model.JobStatus;
import com.seifsheikhelarab.meridian.common.model.JobType;
import com.seifsheikhelarab.meridian.coordinator.db.JobRepository;

/**
 * With {@code meridian.assignment.sink=redis}, the coordinator's scan must <em>enqueue</em> an
 * assignment onto the worker's Redis list rather than execute it in-process: the job stays CLAIMED
 * (no completion is recorded) and no execution row exists until the worker reports back.
 */
@SpringBootTest
@Testcontainers
@TestPropertySource(properties = {
    "meridian.assignment.sink=redis",
    "meridian.worker.poll-interval-ms=999999999",
    "meridian.scan.interval=999999999",
    "meridian.election.interval=999999999",
    "meridian.heartbeat.interval=999999999"
})
@SuppressWarnings("resource")
class RedisSinkEnqueuesTest {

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
    ScanningEngine engine;

    @Autowired
    JobRepository jobs;

    @Autowired
    StringRedisTemplate redisTemplate;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    WorkerIdentity identity;

    @Autowired
    NamedParameterJdbcTemplate jdbc;

    @BeforeEach
    void cleanUp() {
        jdbc.getJdbcTemplate().execute("TRUNCATE job_executions, jobs");
        redisTemplate.delete(redisTemplate.keys(RedisAssignmentSink.KEY_PREFIX + "*"));
    }

    @Test
    @DisplayName("The coordinator enqueues the assignment on Redis and never records a completion itself")
    void coordinatorEnqueuesInsteadOfExecuting() {
        // run_at in the real past: the engine claims with the real clock. The scheduler overrides
        // (initialDelayString bound to the interval) keep the scan and poller from running at all.
        var runAt = Instant.now().minusSeconds(1);
        var job = new Job(UUID.randomUUID(), JobType.ONE_SHOT, "{}", null,
            runAt, JobStatus.SCHEDULED, runAt.minusSeconds(59), 3, 0, null, null);
        jobs.save(job);

        var result = engine.tick();

        assertThat(result.executed()).isEqualTo(1);
        assertThat(result.failures()).isZero();

        // Enqueued, not executed: still CLAIMED with an occurrence key, and no execution row.
        var after = jobs.findById(job.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(JobStatus.CLAIMED);
        assertThat(after.occurrenceKey()).isNotNull();
        assertThat(executionRows(job.id())).isEmpty();

        // The assignment landed on this worker's Redis list, carrying the occurrence key.
        var entries = redisTemplate.opsForList()
            .range(RedisAssignmentSink.KEY_PREFIX + identity.getId(), 0, -1);
        assertThat(entries).hasSize(1);
        var assignment = mapper.readValue(entries.getFirst(), Assignment.class);
        assertThat(assignment.job().id()).isEqualTo(job.id());
        assertThat(assignment.occurrenceKey()).isEqualTo(after.occurrenceKey());
    }

    private List<UUID> executionRows(UUID jobId) {
        return jdbc.query("SELECT id FROM job_executions WHERE job_id = :jobId",
            new MapSqlParameterSource("jobId", jobId),
            (rs, rowNum) -> rs.getObject("id", UUID.class));
    }
}
