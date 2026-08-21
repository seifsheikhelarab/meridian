package com.seifsheikhelarab.meridian.coordinator.scanning;

import org.springframework.scheduling.annotation.Scheduled;

import com.seifsheikhelarab.meridian.coordinator.election.LeaderElection;
import com.seifsheikhelarab.meridian.coordinator.reaping.ClaimedJobReaper;

public class ScanScheduler {

    private final ScanningEngine engine;
    private final ClaimedJobReaper reaper;
    private final LeaderElection leader;

    public ScanScheduler(ScanningEngine engine, ClaimedJobReaper reaper, LeaderElection leader) {
        this.engine = engine;
        this.reaper = reaper;
        this.leader = leader;
    }

    // Spring 7 fires the first invocation immediately unless an initial delay is set; binding it to
    // the same property makes the tests' huge-interval overrides fully disable the scan (and avoids
    // a startup stampede in production).
    @Scheduled(fixedDelayString = "${meridian.scan.interval:5000}",
        initialDelayString = "${meridian.scan.interval:5000}")
    void scan() {
        if (!leader.isLeader()) return;
        reaper.reap();
        engine.tick();
    }
}
