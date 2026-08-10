package com.seifsheikhelarab.meridian.common;

import java.util.UUID;

import org.springframework.stereotype.Component;

@Component
public class WorkerIdentity {

    private final UUID id = UUID.randomUUID();

    public UUID getId() {
        return id;
    }
}
