package com.seifsheikhelarab.meridian.common.model;

import java.time.Instant;
import java.util.UUID;

public record JobExecution(
    UUID id,
    UUID jobId,
    UUID workerId,
    int attempt,
    Instant startedAt,
    Instant finishedAt,
    ExecutionStatus status,
    String errorMessage,
    UUID occurrenceKey
) {}
