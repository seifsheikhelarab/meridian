package com.seifsheikhelarab.meridian.worker.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.seifsheikhelarab.meridian.common.JobHandler;
import com.seifsheikhelarab.meridian.common.model.Job;

@Component
public class LoggingJobHandler implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(LoggingJobHandler.class);

    @Override
    public Result execute(Job job) {
        log.info("Executing job {} of type {} with payload: {}", job.id(), job.jobType(), job.payload());
        return new Result(true, null);
    }
}
