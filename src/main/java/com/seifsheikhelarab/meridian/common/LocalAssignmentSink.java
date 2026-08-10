package com.seifsheikhelarab.meridian.common;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** In-process sink — active unless {@code meridian.assignment.sink=redis} switches to cross-process mode. */
@Component
@ConditionalOnProperty(name = "meridian.assignment.sink", havingValue = "local", matchIfMissing = true)
public class LocalAssignmentSink implements AssignmentSink {

    private final JobHandler handler;

    public LocalAssignmentSink(JobHandler handler) {
        this.handler = handler;
    }

    @Override
    public JobHandler.Result deliver(Assignment assignment) {
        return handler.execute(assignment.job());
    }

    @Override
    public boolean isInProcess() {
        return true;
    }
}
