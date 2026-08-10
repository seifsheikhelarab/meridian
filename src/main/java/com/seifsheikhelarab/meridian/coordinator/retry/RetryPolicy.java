package com.seifsheikhelarab.meridian.coordinator.retry;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Per-occurrence retry schedule (ADR-0003): the coordinator alone computes retry timing.
 * The delay after failed attempt N (1-based) is {@code min(base * 2^(N-1), cap)} plus uniform
 * jitter in {@code [0, jitter)} — so the first retry waits one {@code base}.
 */
@Component
public class RetryPolicy {

    private final Duration base;
    private final Duration cap;
    private final Duration jitter;
    private final int defaultMaxRetries;

    public RetryPolicy(
            @Value("${meridian.retry.base:1000}") long baseMillis,
            @Value("${meridian.retry.cap:60000}") long capMillis,
            @Value("${meridian.retry.jitter:100}") long jitterMillis,
            @Value("${meridian.retry.default-max-retries:3}") int defaultMaxRetries) {
        this.base = Duration.ofMillis(baseMillis);
        this.cap = Duration.ofMillis(capMillis);
        this.jitter = Duration.ofMillis(jitterMillis);
        this.defaultMaxRetries = defaultMaxRetries;
    }

    public Instant nextAttemptAt(int failedAttempt, Instant now) {
        return now.plus(delayAfter(failedAttempt));
    }

    public Duration delayAfter(int failedAttempt) {
        var exponential = base.multipliedBy(1L << Math.min(failedAttempt - 1, 30));
        var capped = exponential.compareTo(cap) < 0 ? exponential : cap;
        return capped.plus(jitterFor());
    }

    private Duration jitterFor() {
        if (jitter.isZero()) {
            return Duration.ZERO;
        }
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(0, jitter.toMillis() + 1));
    }

    /** Whether the given failed attempt (1-based) exhausts the job's retry budget. */
    public boolean isExhausted(int failedAttempt, Integer jobMaxRetries) {
        var max = jobMaxRetries != null ? jobMaxRetries : defaultMaxRetries;
        return failedAttempt >= max;
    }
}
