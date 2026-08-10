package com.seifsheikhelarab.meridian.common;

import java.time.Instant;

/**
 * Terminal execution outcome reported by a worker to the coordinator (ADR-0004).
 * The coordinator alone turns this into an execution row and the retry/dead-letter
 * transition — the worker never writes execution rows or touches scheduling state.
 *
 * @param startedAt when the worker began executing the job
 * @param success   whether the execution completed successfully
 * @param errorMessage failure detail, when {@code success} is false
 */
public record CompletionReport(Instant startedAt, boolean success, String errorMessage) {
}
