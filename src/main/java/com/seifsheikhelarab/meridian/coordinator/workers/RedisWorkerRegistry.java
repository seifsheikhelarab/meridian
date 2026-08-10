package com.seifsheikhelarab.meridian.coordinator.workers;

import java.util.List;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.seifsheikhelarab.meridian.coordinator.heartbeat.HeartbeatService;

/**
 * Phase 4 worker discovery: reads the live fleet from Redis heartbeat keys
 * ({@code heartbeat:{workerId}}). A key exists only while its worker refreshes it (TTL 10s,
 * refreshed every 3s), so key presence == liveness — no separate registry or deregistration
 * protocol. Active when {@code meridian.assignment.sink=redis} (mirrors {@code RedisAssignmentSink}).
 *
 * <p>KEYS is O(N) and blocks the Redis connection briefly, but the fleet is tiny by design
 * (local dev, a handful of nodes); SCAN would be the upgrade if the fleet ever grows.
 */
@Component
@ConditionalOnProperty(name = "meridian.assignment.sink", havingValue = "redis")
public class RedisWorkerRegistry implements WorkerRegistry {

    private final StringRedisTemplate redis;

    public RedisWorkerRegistry(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public List<UUID> liveWorkers() {
        return redis.keys(HeartbeatService.KEY_PREFIX + "*").stream()
            .map(key -> UUID.fromString(key.substring(HeartbeatService.KEY_PREFIX.length())))
            .sorted()
            .toList();
    }
}
