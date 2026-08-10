package com.seifsheikhelarab.meridian.coordinator.election;

import java.time.Duration;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.seifsheikhelarab.meridian.common.WorkerIdentity;

@Component
public class LeaderElection {

    private static final String LOCK_KEY = "scheduler:leader";
    private static final Duration TTL = Duration.ofSeconds(10);

    private final LeaderState state;

    public LeaderElection(RedisLeaderLock lock, WorkerIdentity identity) {
        this.state = new LeaderState(lock, LOCK_KEY, identity.getId().toString(), TTL);
    }

    @Scheduled(fixedRateString = "${meridian.election.interval:3000}",
        initialDelayString = "${meridian.election.interval:3000}")
    void attempt() {
        state.attempt();
    }

    public boolean isLeader() {
        return state.isLeader();
    }
}
