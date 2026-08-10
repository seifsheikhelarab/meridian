package com.seifsheikhelarab.meridian.coordinator.election;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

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
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@Testcontainers
@TestPropertySource(properties = {
    "meridian.scan.interval=999999999",
    "meridian.election.interval=999999999",
    "meridian.heartbeat.interval=999999999"
})
@SuppressWarnings("resource")
class RedisLeaderLockTest {

    private static final String KEY = "test:leader";
    private static final Duration TTL = Duration.ofSeconds(30);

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
    RedisLeaderLock lock;

    @BeforeEach
    void cleanUp() {
        redisTemplate.delete(KEY);
    }

    @Test
    @DisplayName("Acquire is exclusive: only one node holds the lock")
    void acquireIsExclusive() {
        assertThat(lock.acquire(KEY, "a", TTL)).isTrue();
        assertThat(lock.acquire(KEY, "b", TTL)).isFalse();
    }

    @Test
    @DisplayName("The owner can renew its own lock")
    void renewSucceedsForOwner() {
        lock.acquire(KEY, "a", TTL);

        assertThat(lock.renew(KEY, "a", TTL)).isTrue();
        assertThat(redisTemplate.opsForValue().get(KEY)).isEqualTo("a");
    }

    @Test
    @DisplayName("After the lock expires and another node takes it, the old node cannot renew — no split-brain")
    void renewFailsAfterTakeover() {
        lock.acquire(KEY, "a", TTL);
        redisTemplate.delete(KEY); // simulate TTL expiry
        lock.acquire(KEY, "b", TTL);

        assertThat(lock.renew(KEY, "a", TTL)).isFalse();
        assertThat(redisTemplate.opsForValue().get(KEY)).isEqualTo("b");
    }
}
