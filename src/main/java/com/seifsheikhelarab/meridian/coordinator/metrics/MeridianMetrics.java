package com.seifsheikhelarab.meridian.coordinator.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.seifsheikhelarab.meridian.common.RedisAssignmentSink;
import com.seifsheikhelarab.meridian.coordinator.workers.WorkerRegistry;

/**
 * Phase 6 domain metrics, exported by Micrometer at {@code /actuator/prometheus}:
 *
 * <ul>
 *   <li>{@code meridian.workers.active} (gauge) — live workers, via the {@link WorkerRegistry}
 *       (the same liveness view the reaper uses, so the gauge and reaping can't drift apart)</li>
 *   <li>{@code meridian.queue.depth} (gauge) — assignments sitting in every worker's {@code assigned:} list</li>
 *   <li>{@code meridian.jobs.completed} / {@code meridian.jobs.failed} (counters) — terminal outcomes,
 *       incremented by {@code recordCompletion} (the single funnel for both local and reported completions)</li>
 *   <li>{@code meridian.leader.changes} (counter) — times this node acquired leadership</li>
 * </ul>
 *
 * The gauges read Redis on each scrape — KEYS + LLEN are O(N), fine for the small fleet this
 * project targets (same tradeoff as {@code RedisWorkerRegistry}). Counters are zero when nothing
 * has happened yet, so the "jobs/sec" rate in Grafana is well-defined from the start.
 */
@Component
public class MeridianMetrics {

    private final StringRedisTemplate redis;
    private final WorkerRegistry workers;

    public final Counter jobsCompleted;
    public final Counter jobsFailed;
    public final Counter jobsDeadLettered;
    public final Counter leaderAcquired;

    public MeridianMetrics(MeterRegistry registry, StringRedisTemplate redis, WorkerRegistry workers) {
        this.redis = redis;
        this.workers = workers;
        this.jobsCompleted = Counter.builder("meridian.jobs.completed")
            .description("Jobs that reached a terminal COMPLETED state")
            .register(registry);
        this.jobsFailed = Counter.builder("meridian.jobs.failed")
            .description("Execution attempts recorded as failed")
            .register(registry);
        this.jobsDeadLettered = Counter.builder("meridian.jobs.dead_lettered")
            .description("Jobs that exhausted their retry budget and were dead-lettered")
            .register(registry);
        this.leaderAcquired = Counter.builder("meridian.leader.changes")
            .description("Times this node acquired leadership")
            .register(registry);
        // Lambdas rather than method references on `this`: the Eclipse JDT null analysis flags the
        // implicit receiver of `MeridianMetrics::method` as an unchecked conversion to @NonNull.
        Gauge.builder("meridian.workers.active", this, m -> m.activeWorkers())
            .description("Live workers (same liveness view as the reaper)")
            .register(registry);
        Gauge.builder("meridian.queue.depth", this, m -> m.queueDepth())
            .description("Assignments waiting in workers' Redis queues")
            .register(registry);
    }

    private long activeWorkers() {
        return workers.liveWorkers().size();
    }

    private long queueDepth() {
        long depth = 0;
        for (var key : redis.keys(RedisAssignmentSink.KEY_PREFIX + "*")) {
            depth += redis.opsForList().size(key);
        }
        return depth;
    }
}
