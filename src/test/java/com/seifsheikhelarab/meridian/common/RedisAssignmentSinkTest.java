package com.seifsheikhelarab.meridian.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.ObjectMapper;
import com.seifsheikhelarab.meridian.common.model.Job;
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
class RedisAssignmentSinkTest {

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
    StringRedisTemplate redisTemplate;

    @Autowired
    ObjectMapper mapper;

    @BeforeEach
    void cleanUp() {
        redisTemplate.delete(redisTemplate.keys("assigned:*"));
    }

    @Test
    @DisplayName("Deliver serializes the assignment onto the worker's Redis list")
    void deliverPushesJsonToTheWorkersList() {
        var sink = new RedisAssignmentSink(redisTemplate, mapper);
        var job = job("{\"hello\": \"meridian\"}");
        var worker = UUID.randomUUID();
        var occurrenceKey = UUID.randomUUID();

        var result = sink.deliver(new Assignment(job, worker, occurrenceKey));

        assertThat(result.success()).isTrue();
        var key = RedisAssignmentSink.KEY_PREFIX + worker;
        var entries = redisTemplate.opsForList().range(key, 0, -1);
        assertThat(entries).hasSize(1);
        var roundTripped = mapper.readValue(entries.getFirst(), Assignment.class);
        assertThat(roundTripped.workerId()).isEqualTo(worker);
        assertThat(roundTripped.occurrenceKey()).isEqualTo(occurrenceKey);
        assertThat(roundTripped.job()).isEqualTo(job);
    }

    @Test
    @DisplayName("The worker-side poller consumes the assignment and executes it")
    void workerPollerConsumesAndExecutes() {
        var sink = new RedisAssignmentSink(redisTemplate, mapper);
        var handler = new RecordingHandler();
        var worker = UUID.randomUUID();
        var poller = new WorkerPoller(redisTemplate, mapper, worker, handler);
        var job = job("{\"hello\": \"meridian\"}");

        sink.deliver(new Assignment(job, worker, job.occurrenceKey()));

        var consumed = poller.poll();

        assertThat(consumed).isPresent();
        assertThat(consumed.orElseThrow().id()).isEqualTo(job.id());
        assertThat(handler.executed).containsExactly(job.id());
        var key = RedisAssignmentSink.KEY_PREFIX + worker;
        assertThat(redisTemplate.opsForList().size(key)).isZero();
        assertThat(poller.poll()).isEmpty();
    }

    @Test
    @DisplayName("Deliveries are consumed FIFO and stay isolated per worker")
    void deliveriesAreFifoAndIsolatedPerWorker() {
        var sink = new RedisAssignmentSink(redisTemplate, mapper);
        var workerA = UUID.randomUUID();
        var workerB = UUID.randomUUID();
        var handlerA = new RecordingHandler();
        var pollerA = new WorkerPoller(redisTemplate, mapper, workerA, handlerA);
        var handlerB = new RecordingHandler();
        var pollerB = new WorkerPoller(redisTemplate, mapper, workerB, handlerB);
        var job1 = job("one");
        var job2 = job("two");
        var job3 = job("three");

        sink.deliver(new Assignment(job1, workerA, job1.occurrenceKey()));
        sink.deliver(new Assignment(job2, workerA, job2.occurrenceKey()));
        sink.deliver(new Assignment(job3, workerB, job3.occurrenceKey()));

        assertThat(pollerA.poll().orElseThrow().id()).isEqualTo(job1.id());
        assertThat(pollerA.poll().orElseThrow().id()).isEqualTo(job2.id());
        assertThat(pollerA.poll()).isEmpty();
        assertThat(handlerA.executed).containsExactly(job1.id(), job2.id());

        assertThat(pollerB.poll().orElseThrow().id()).isEqualTo(job3.id());
        assertThat(handlerB.executed).containsExactly(job3.id());
        assertThat(redisTemplate.opsForList().size(RedisAssignmentSink.KEY_PREFIX + workerA)).isZero();
        assertThat(redisTemplate.opsForList().size(RedisAssignmentSink.KEY_PREFIX + workerB)).isZero();
    }

    private static Job job(String payload) {
        return new Job(UUID.randomUUID(), JobType.ONE_SHOT, payload, null,
            Instant.parse("2026-08-09T10:00:00Z"),
            JobStatus.SCHEDULED,
            Instant.parse("2026-08-09T09:00:00Z"),
            3, 0, null, UUID.randomUUID());
    }

    /** Worker-side poller: BLPOPs its own list, deserializes, and executes via the handler. */
    private static class WorkerPoller {

        private final StringRedisTemplate redis;
        private final ObjectMapper mapper;
        private final UUID workerId;
        private final JobHandler handler;

        WorkerPoller(StringRedisTemplate redis, ObjectMapper mapper, UUID workerId, JobHandler handler) {
            this.redis = redis;
            this.mapper = mapper;
            this.workerId = workerId;
            this.handler = handler;
        }

        Optional<Job> poll() {
            var raw = redis.opsForList().leftPop(RedisAssignmentSink.KEY_PREFIX + workerId);
            if (raw == null) {
                return Optional.empty();
            }
            var assignment = mapper.readValue(raw, Assignment.class);
            handler.execute(assignment.job());
            return Optional.of(assignment.job());
        }
    }

    private static class RecordingHandler implements JobHandler {

        final List<UUID> executed = new ArrayList<>();

        @Override
        public Result execute(Job job) {
            executed.add(job.id());
            return new Result(true, null);
        }
    }
}
