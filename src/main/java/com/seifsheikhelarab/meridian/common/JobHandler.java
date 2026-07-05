package com.seifsheikhelarab.meridian.common;

import com.seifsheikhelarab.meridian.common.model.Job;

@FunctionalInterface
public interface JobHandler {

    Result execute(Job job);

    record Result(boolean success, String errorMessage) {}
}
