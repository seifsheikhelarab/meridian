package com.seifsheikhelarab.meridian.coordinator.election;

import java.time.Duration;
import java.util.List;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Redis-backed leader lock (Phase 3): {@code SET key identity NX PX ttl} to acquire, and a
 * renew-if-owner Lua script so only the current holder can extend the lease.
 */
@Component
public class RedisLeaderLock {

    private static final RedisScript<Long> RENEW_IF_OWNER = RedisScript.of("""
        if redis.call('get', KEYS[1]) == ARGV[1] then
            return redis.call('pexpire', KEYS[1], ARGV[2])
        else
            return 0
        end
        """, Long.class);

    private final StringRedisTemplate redis;

    public RedisLeaderLock(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public boolean acquire(String key, String identity, Duration ttl) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, identity, ttl));
    }

    public boolean renew(String key, String identity, Duration ttl) {
        var renewed = redis.execute(RENEW_IF_OWNER, List.of(key), identity, String.valueOf(ttl.toMillis()));
        return Long.valueOf(1L).equals(renewed);
    }
}
