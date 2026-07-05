package com.seifsheikhelarab.meridian.coordinator.scanning;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "meridian.jdbc.enabled", havingValue = "true", matchIfMissing = true)
public class ScanScheduler {

    private static final Logger log = LoggerFactory.getLogger(ScanScheduler.class);

    private final ScanningEngine engine;

    public ScanScheduler(ScanningEngine engine) {
        this.engine = engine;
    }

    @Scheduled(fixedDelayString = "${meridian.scan.interval:5000}")
    void scan() {
        var result = engine.tick();
        if (result.executed() > 0) {
            log.info("Scan complete: {} executed, {} failures", result.executed(), result.failures());
        }
    }
}
