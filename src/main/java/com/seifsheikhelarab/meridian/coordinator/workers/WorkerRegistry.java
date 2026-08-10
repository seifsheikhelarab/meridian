package com.seifsheikhelarab.meridian.coordinator.workers;

import java.util.List;
import java.util.UUID;

/**
 * Answers "which workers can take work right now" for the coordinator's scan loop (Phase 4).
 * The local implementation always returns this process; the Redis implementation reads live
 * heartbeat keys. The returned order is deterministic so the engine's round-robin is fair
 * across ticks.
 */
public interface WorkerRegistry {

    /** Live workers in a stable order; empty when no worker can take work. */
    List<UUID> liveWorkers();
}
