package com.seifsheikhelarab.meridian.coordinator.workers;

import java.util.List;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.seifsheikhelarab.meridian.common.WorkerIdentity;

/**
 * In-process registry — active unless {@code meridian.assignment.sink=redis} switches to
 * cross-process mode. The only worker is this process itself, so every assignment stays local
 * (mirrors {@code LocalAssignmentSink}).
 */
@Component
@ConditionalOnProperty(name = "meridian.assignment.sink", havingValue = "local", matchIfMissing = true)
public class LocalWorkerRegistry implements WorkerRegistry {

    private final WorkerIdentity identity;

    public LocalWorkerRegistry(WorkerIdentity identity) {
        this.identity = identity;
    }

    @Override
    public List<UUID> liveWorkers() {
        return List.of(identity.getId());
    }
}
