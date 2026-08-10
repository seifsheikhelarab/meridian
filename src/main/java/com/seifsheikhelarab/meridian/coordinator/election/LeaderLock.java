package com.seifsheikhelarab.meridian.coordinator.election;

import java.time.Duration;

public interface LeaderLock {

    boolean acquire(String key, String identity, Duration ttl);

    boolean renew(String key, String identity, Duration ttl);
}
