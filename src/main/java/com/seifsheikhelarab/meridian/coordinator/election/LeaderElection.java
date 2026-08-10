package com.seifsheikhelarab.meridian.coordinator.election;

import java.time.Duration;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.seifsheikhelarab.meridian.common.WorkerIdentity;
import com.seifsheikhelarab.meridian.coordinator.metrics.MeridianMetrics;

@Component
public class LeaderElection {

    private static final String LOCK_KEY = "scheduler:leader";
    private static final Duration TTL = Duration.ofSeconds(10);

    private final LeaderState state;
    private final MeridianMetrics metrics;
    /** Previous attempt's leadership, to count acquisitions (transitions into leadership) once. */
    private boolean wasLeader = false;

    public LeaderElection(RedisLeaderLock lock, WorkerIdentity identity, MeridianMetrics metrics) {
        this.state = new LeaderState(lock, LOCK_KEY, identity.getId().toString(), TTL);
        this.metrics = metrics;
    }

    @Scheduled(fixedRateString = "${meridian.election.interval:3000}",
        initialDelayString = "${meridian.election.interval:3000}")
    void attempt() {
        state.attempt();
        if (state.isLeader()) {
            if (!wasLeader) {
                wasLeader = true;
                metrics.leaderAcquired();
            }
        } else {
            wasLeader = false;
        }
    }

    public boolean isLeader() {
        return state.isLeader();
    }
}
