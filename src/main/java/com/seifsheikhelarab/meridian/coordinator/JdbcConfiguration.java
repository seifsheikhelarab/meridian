package com.seifsheikhelarab.meridian.coordinator;

import java.time.Clock;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.seifsheikhelarab.meridian.common.AssignmentSink;
import com.seifsheikhelarab.meridian.common.WorkerIdentity;
import com.seifsheikhelarab.meridian.coordinator.db.JobRepository;
import com.seifsheikhelarab.meridian.coordinator.reaping.ClaimedJobReaper;
import com.seifsheikhelarab.meridian.coordinator.rest.JobController;
import com.seifsheikhelarab.meridian.coordinator.scanning.ScanningEngine;
import com.seifsheikhelarab.meridian.coordinator.scanning.ScanScheduler;
import com.seifsheikhelarab.meridian.coordinator.election.LeaderElection;

@Configuration
@ConditionalOnProperty(name = "meridian.jdbc.enabled", havingValue = "true", matchIfMissing = true)
public class JdbcConfiguration {

    @Bean
    JobController jobController(JobRepository jobs) {
        return new JobController(jobs);
    }

    @Bean
    ScanningEngine scanningEngine(JobRepository jobs, AssignmentSink sink, WorkerIdentity identity, Clock clock) {
        return new ScanningEngine(jobs, sink, identity, clock);
    }

    @Bean
    ClaimedJobReaper claimedJobReaper(JobRepository jobs, Clock clock,
            @Value("${meridian.lease.ttl:60s}") Duration leaseTtl) {
        return new ClaimedJobReaper(jobs, clock, leaseTtl);
    }

    @Bean
    ScanScheduler scanScheduler(ScanningEngine engine, ClaimedJobReaper reaper, LeaderElection leader) {
        return new ScanScheduler(engine, reaper, leader);
    }
}
