package com.seifsheikhelarab.meridian.coordinator.retry;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RetryPolicyTest {

    private static final Instant NOW = Instant.parse("2026-08-09T10:00:00Z");

    @Test
    @DisplayName("The first retry waits one base delay")
    void firstRetryWaitsOneBase() {
        var policy = new RetryPolicy(1000, 60000, 0, 3);

        assertThat(policy.delayAfter(1)).isEqualTo(Duration.ofSeconds(1));
    }

    @Test
    @DisplayName("The backoff doubles with each failed attempt")
    void backoffDoubles() {
        var policy = new RetryPolicy(1000, 60000, 0, 3);

        assertThat(policy.delayAfter(2)).isEqualTo(Duration.ofSeconds(2));
        assertThat(policy.delayAfter(3)).isEqualTo(Duration.ofSeconds(4));
    }

    @Test
    @DisplayName("The backoff is capped")
    void backoffIsCapped() {
        var policy = new RetryPolicy(1000, 5000, 0, 3);

        assertThat(policy.delayAfter(10)).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    @DisplayName("Jitter stays within its bounds")
    void jitterStaysWithinBounds() {
        var policy = new RetryPolicy(1000, 60000, 200, 3);

        for (int i = 0; i < 100; i++) {
            var delay = policy.delayAfter(1);
            assertThat(delay).isBetween(
                Duration.ofSeconds(1),
                Duration.ofSeconds(1).plusMillis(200));
        }
    }

    @Test
    @DisplayName("nextAttemptAt is now plus the delay")
    void nextAttemptAtIsNowPlusDelay() {
        var policy = new RetryPolicy(1000, 60000, 0, 3);

        assertThat(policy.nextAttemptAt(1, NOW)).isEqualTo(NOW.plusSeconds(1));
    }

    @Test
    @DisplayName("The budget is exhausted at the job's max retries, or the default when unset")
    void exhaustsAtMaxRetries() {
        var policy = new RetryPolicy(1000, 60000, 0, 3);

        assertThat(policy.isExhausted(1, 1)).isTrue();
        assertThat(policy.isExhausted(1, 3)).isFalse();
        assertThat(policy.isExhausted(3, 3)).isTrue();
        assertThat(policy.isExhausted(4, null)).isTrue();
        assertThat(policy.isExhausted(2, null)).isFalse();
    }
}
