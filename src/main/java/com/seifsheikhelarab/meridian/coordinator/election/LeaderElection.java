package com.seifsheikhelarab.meridian.coordinator.election;

import java.time.Duration;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.seifsheikhelarab.meridian.common.WorkerIdentity;
import com.seifsheikhelarab.meridian.coordinator.metrics.MeridianMetrics;

/**
 * Leader election (Phase 3): a Redis lock ({@code scheduler:leader}) acquired with SET NX PX and
 * renewed only by the current holder — the lock value is this node's identity, and a renewal that
 * doesn't match it steps this node down; the next tick lets any node grab the expired lock.
 */
@Component
public class LeaderElection {

    private static final String LOCK_KEY = "scheduler:leader";
    private static final Duration TTL = Duration.ofSeconds(10);

    private final String identity;
    private final RedisLeaderLock lock;
    private final MeridianMetrics metrics;

    private volatile boolean leader = false;
    /** Previous tick's leadership, to count acquisitions (transitions into leadership) once. */
    private boolean wasLeader = false;

    public LeaderElection(RedisLeaderLock lock, WorkerIdentity identity, MeridianMetrics metrics) {
        this.identity = identity.getId().toString();
        this.lock = lock;
        this.metrics = metrics;
    }

    @Scheduled(fixedRateString = "${meridian.election.interval:3000}",
        initialDelayString = "${meridian.election.interval:3000}")
    void attempt() {
        if (leader) {
            if (!lock.renew(LOCK_KEY, identity, TTL)) {
                leader = false;
            }
        } else {
            leader = lock.acquire(LOCK_KEY, identity, TTL);
        }
        if (leader && !wasLeader) {
            wasLeader = true;
            metrics.leaderAcquired.increment();
        } else if (!leader) {
            wasLeader = false;
        }
    }

    public boolean isLeader() {
        return leader;
    }
}
