package com.seifsheikhelarab.meridian.common;

import java.util.UUID;

import com.seifsheikhelarab.meridian.common.model.Job;

/**
 * A unit of work handed from the coordinator to a worker: one {@link Job} destined for one worker.
 * The {@code occurrenceKey} (ADR-0001) is fixed across retries and reassignments so a re-delivered
 * assignment can be deduplicated at the destination side-effect.
 */
public record Assignment(Job job, UUID workerId, UUID occurrenceKey) {
}
