package com.seifsheikhelarab.meridian.coordinator.reaping;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.common.model.JobStatus;
import com.seifsheikhelarab.meridian.common.model.JobType;
import com.seifsheikhelarab.meridian.coordinator.workers.WorkerRegistry;
import com.seifsheikhelarab.meridian.support.InMemoryJobRepository;

class ClaimedJobReaperTest {

    private static final Instant NOW = Instant.parse("2026-08-09T10:00:00Z");

    private final InMemoryJobRepository jobs = new InMemoryJobRepository();

    @Test
    @DisplayName("Reclaims only claims older than the lease TTL, leaving fresh claims alone")
    void reapsOnlyExpiredClaims() {
        var stale = job(NOW.minusSeconds(121));
        jobs.seed(stale);
        jobs.claimDue(NOW.minusSeconds(120), 10); // stale claimed at NOW-120s
        var fresh = job(NOW.minusSeconds(1));
        jobs.seed(fresh);
        jobs.claimDue(NOW, 10);                   // fresh claimed at NOW

        assertThat(reaper().reap()).isEqualTo(1);
        assertThat(jobs.findById(stale.id()).orElseThrow().status()).isEqualTo(JobStatus.SCHEDULED);
        assertThat(jobs.findById(fresh.id()).orElseThrow().status()).isEqualTo(JobStatus.CLAIMED);
    }

    @Test
    @DisplayName("Reaps nothing when every claim is within the lease")
    void reapsNothingWhenClaimsAreFresh() {
        jobs.seed(job());
        jobs.claimDue(NOW, 10);

        assertThat(reaper().reap()).isZero();
    }

    @Test
    @DisplayName("A stale claim whose worker is still heartbeating is never reclaimed (ADR-0005)")
    void doesNotReapClaimsHeldByLiveWorkers() {
        var job = job(NOW.minusSeconds(121));
        jobs.seed(job);
        jobs.claimDue(NOW.minusSeconds(120), 10);
        var worker = UUID.randomUUID();
        jobs.recordDelivery(job.id(), worker);

        var reaper = new ClaimedJobReaper(jobs, new FixedRegistry(worker),
            Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofSeconds(60));

        assertThat(reaper.reap()).isZero();
        // Still claimed and held by the live worker: the next re-delivery would double-execute it.
        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.CLAIMED);
    }

    @Test
    @DisplayName("A stale claim whose worker stopped heartbeating is reclaimed for re-delivery")
    void reapsClaimsHeldByDeadWorkers() {
        var job = job(NOW.minusSeconds(121));
        jobs.seed(job);
        jobs.claimDue(NOW.minusSeconds(120), 10);
        var deadWorker = UUID.randomUUID();
        jobs.recordDelivery(job.id(), deadWorker);

        var reaper = new ClaimedJobReaper(jobs, new FixedRegistry(UUID.randomUUID()),
            Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofSeconds(60));

        assertThat(reaper.reap()).isEqualTo(1);
        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.SCHEDULED);
    }

    private ClaimedJobReaper reaper() {
        return new ClaimedJobReaper(jobs, new FixedRegistry(),
            Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofSeconds(60));
    }

    private static class FixedRegistry implements WorkerRegistry {
        private final List<UUID> live;

        FixedRegistry(UUID... live) {
            this.live = List.of(live);
        }

        @Override
        public List<UUID> liveWorkers() {
            return live;
        }
    }

    private static Job job(Instant runAt) {
        return new Job(UUID.randomUUID(), JobType.ONE_SHOT, "{}", null,
            runAt, JobStatus.SCHEDULED, NOW.minusSeconds(60), 3, 0, null, null);
    }

    private static Job job() {
        return job(NOW.minusSeconds(1));
    }
}
