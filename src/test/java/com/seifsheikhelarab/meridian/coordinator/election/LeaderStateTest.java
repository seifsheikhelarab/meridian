package com.seifsheikhelarab.meridian.coordinator.election;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LeaderStateTest {

    private static final String KEY = "scheduler:leader";
    private static final String IDENTITY = "worker-1";
    private static final Duration TTL = Duration.ofSeconds(10);

    @Test
    @DisplayName("Acquires leadership when the lock is free")
    void acquiresLeadershipWhenLockIsFree() {
        var lock = new FakeLock();
        var state = new LeaderState(lock, KEY, IDENTITY, TTL);

        state.attempt();

        assertThat(state.isLeader()).isTrue();
        assertThat(lock.acquired).containsExactly(IDENTITY);
    }

    @Test
    @DisplayName("Stays a follower when the lock is taken")
    void staysFollowerWhenLockIsTaken() {
        var lock = new FakeLock();
        lock.taken = true;
        var state = new LeaderState(lock, KEY, IDENTITY, TTL);

        state.attempt();

        assertThat(state.isLeader()).isFalse();
        assertThat(lock.acquired).isEmpty();
    }

    @Test
    @DisplayName("Renews leadership while still holding the lock")
    void renewsLeadershipWhileHoldingTheLock() {
        var lock = new FakeLock();
        var state = new LeaderState(lock, KEY, IDENTITY, TTL);
        state.attempt();

        state.attempt();

        assertThat(state.isLeader()).isTrue();
        assertThat(lock.renewed).containsExactly(IDENTITY);
    }

    @Test
    @DisplayName("Steps down when renewal fails")
    void stepsDownWhenRenewalFails() {
        var lock = new FakeLock();
        var state = new LeaderState(lock, KEY, IDENTITY, TTL);
        state.attempt();
        lock.failRenew = true;

        state.attempt();

        assertThat(state.isLeader()).isFalse();
    }

    @Test
    @DisplayName("Re-acquires leadership after stepping down")
    void reacquiresAfterSteppingDown() {
        var lock = new FakeLock();
        var state = new LeaderState(lock, KEY, IDENTITY, TTL);
        state.attempt();
        lock.failRenew = true;
        state.attempt();
        lock.failRenew = false;
        lock.taken = false;

        state.attempt();

        assertThat(state.isLeader()).isTrue();
        assertThat(lock.acquired).containsExactly(IDENTITY, IDENTITY);
    }

    private static class FakeLock implements LeaderLock {

        boolean taken = false;
        boolean failRenew = false;
        final List<String> acquired = new ArrayList<>();
        final List<String> renewed = new ArrayList<>();

        @Override
        public boolean acquire(String key, String identity, Duration ttl) {
            if (taken) {
                return false;
            }
            taken = true;
            acquired.add(identity);
            return true;
        }

        @Override
        public boolean renew(String key, String identity, Duration ttl) {
            renewed.add(identity);
            return !failRenew;
        }
    }
}
