package com.seifsheikhelarab.meridian.common;

public interface AssignmentSink {

    JobHandler.Result deliver(Assignment assignment);

    /**
     * Whether {@link #deliver} executes the job in-process and returns its result ({@code true}),
     * or merely enqueues it for a worker to pick up ({@code false}). The coordinator only records
     * completion itself for in-process sinks; enqueued jobs stay CLAIMED until the worker reports.
     */
    default boolean isInProcess() {
        return false;
    }
}
