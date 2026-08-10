package com.seifsheikhelarab.meridian.coordinator.election;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class LeaderState {

    private static final Logger log = LoggerFactory.getLogger(LeaderState.class);

    private final LeaderLock lock;
    private final String key;
    private final String identity;
    private final Duration ttl;

    private volatile boolean leader = false;

    public LeaderState(LeaderLock lock, String key, String identity, Duration ttl) {
        this.lock = lock;
        this.key = key;
        this.identity = identity;
        this.ttl = ttl;
    }

    public void attempt() {
        if (leader) {
            if (lock.renew(key, identity, ttl)) {
                return;
            }
            log.warn("Lost leadership");
            leader = false;
        } else if (lock.acquire(key, identity, ttl)) {
            log.info("Became leader");
            leader = true;
        }
    }

    public boolean isLeader() {
        return leader;
    }
}
