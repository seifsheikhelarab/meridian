package com.seifsheikhelarab.meridian.common;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Cross-process {@link AssignmentSink}: serializes each {@link Assignment} to JSON and pushes it onto
 * the worker's per-worker list ({@code assigned:{workerId}}). The worker polls its own list and executes.
 * Active when {@code meridian.assignment.sink=redis} — Phase 4 cross-process mode (pairs with
 * {@code AssignmentPoller}).
 */
@Component
@ConditionalOnProperty(name = "meridian.assignment.sink", havingValue = "redis")
public class RedisAssignmentSink implements AssignmentSink {

    public static final String KEY_PREFIX = "assigned:";

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    public RedisAssignmentSink(StringRedisTemplate redis, ObjectMapper mapper) {
        this.redis = redis;
        this.mapper = mapper;
    }

    @Override
    public JobHandler.Result deliver(Assignment assignment) {
        try {
            redis.opsForList().rightPush(
                KEY_PREFIX + assignment.workerId(),
                mapper.writeValueAsString(assignment));
            return new JobHandler.Result(true, null);
        } catch (JacksonException e) {
            return new JobHandler.Result(false, "failed to serialize assignment: " + e.getMessage());
        }
    }
}
