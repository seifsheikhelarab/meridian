package com.seifsheikhelarab.meridian.coordinator.workers;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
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

import com.seifsheikhelarab.meridian.common.RedisAssignmentSink;
import com.seifsheikhelarab.meridian.coordinator.heartbeat.HeartbeatService;

/**
 * Unit-level coverage for {@link RedisWorkerRegistry} (ADR-0006): heartbeat-key discovery,
 * deterministic ordering, and that only heartbeat keys count as live workers.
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
class RedisWorkerRegistryTest {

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
    WorkerRegistry registry;

    @Autowired
    StringRedisTemplate redisTemplate;

    @BeforeEach
    void cleanUp() {
        redisTemplate.delete(redisTemplate.keys("*"));
    }

    @Test
    @DisplayName("Returns every live heartbeat worker as a UUID, in deterministic sorted order")
    void returnsLiveWorkersFromHeartbeatKeys() {
        var w1 = UUID.randomUUID();
        var w2 = UUID.randomUUID();
        seedHeartbeat(w1);
        seedHeartbeat(w2);

        var live = registry.liveWorkers();

        var sorted = List.of(w1, w2).stream().sorted().toList();
        assertThat(live).containsExactly(sorted.get(0), sorted.get(1));
    }

    @Test
    @DisplayName("Ignores non-heartbeat keys; empty fleet when nothing is beating")
    void ignoresNonHeartbeatKeysAndReturnsEmpty() {
        redisTemplate.opsForValue().set(RedisAssignmentSink.KEY_PREFIX + UUID.randomUUID(), "[]");
        redisTemplate.opsForValue().set("scheduler:leader", "some-node");

        assertThat(registry.liveWorkers()).isEmpty();

        var worker = UUID.randomUUID();
        seedHeartbeat(worker);
        assertThat(registry.liveWorkers()).containsExactly(worker);
    }

    private void seedHeartbeat(UUID workerId) {
        redisTemplate.opsForValue().set(
            HeartbeatService.KEY_PREFIX + workerId,
            Instant.now().toString(),
            Duration.ofSeconds(10));
    }
}
