package com.seifsheikhelarab.meridian.coordinator.heartbeat;

import java.time.Duration;
import java.time.Instant;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.seifsheikhelarab.meridian.common.WorkerIdentity;

@Component
public class HeartbeatService {

    /** Redis key prefix for live-worker heartbeats; read by the coordinator's {@code RedisWorkerRegistry}. */
    public static final String KEY_PREFIX = "heartbeat:";

    private static final Duration TTL = Duration.ofSeconds(10);

    private final StringRedisTemplate redis;
    private final WorkerIdentity identity;

    public HeartbeatService(StringRedisTemplate redis, WorkerIdentity identity) {
        this.redis = redis;
        this.identity = identity;
    }

    @Scheduled(fixedRateString = "${meridian.heartbeat.interval:3000}",
        initialDelayString = "${meridian.heartbeat.interval:3000}")
    void beat() {
        redis.opsForValue().set(
            KEY_PREFIX + identity.getId(),
            Instant.now().toString(),
            TTL);
    }
}
