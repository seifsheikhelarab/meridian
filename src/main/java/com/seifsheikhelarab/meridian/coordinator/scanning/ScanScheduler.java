package com.seifsheikhelarab.meridian.coordinator.scanning;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import com.seifsheikhelarab.meridian.coordinator.election.LeaderElection;
import com.seifsheikhelarab.meridian.coordinator.reaping.ClaimedJobReaper;

public class ScanScheduler {

    private static final Logger log = LoggerFactory.getLogger(ScanScheduler.class);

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
        var result = engine.tick();
        if (result.executed() > 0) {
            log.info("Scan complete: {} delivered, {} failures", result.executed(), result.failures());
        }
    }
}
