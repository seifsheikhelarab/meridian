package com.seifsheikhelarab.meridian.common.model;

public enum JobStatus {
    SCHEDULED,
    CLAIMED,
    COMPLETED,
    /** Legacy terminal state from before ADR-0003 retries; no longer written, but must stay for valueOf on old rows. */
    FAILED,
    DEAD_LETTER
}
