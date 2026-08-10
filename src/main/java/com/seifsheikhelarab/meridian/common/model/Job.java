package com.seifsheikhelarab.meridian.common.model;

import java.time.Instant;
import java.util.UUID;

public record Job(
    UUID id,
    JobType jobType,
    String payload,
    String cronExpr,
    Instant runAt,
    JobStatus status,
    Instant createdAt,
    Integer maxRetries,
    int attempt,
    Instant nextAttemptAt,
    UUID occurrenceKey
) {}
