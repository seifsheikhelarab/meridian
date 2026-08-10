package com.seifsheikhelarab.meridian.worker.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.seifsheikhelarab.meridian.common.JobHandler;
import com.seifsheikhelarab.meridian.common.model.Job;

/**
 * Demo handler: logs the job and succeeds. With {@code meridian.handler.job-duration-ms} set
 * (default 0), it sleeps first — used by the Phase 5 chaos test to keep jobs in flight long
 * enough to kill a worker mid-execution, and handy for load tests.
 */
@Component
public class LoggingJobHandler implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(LoggingJobHandler.class);

    private final long jobDurationMillis;

    public LoggingJobHandler(@Value("${meridian.handler.job-duration-ms:0}") long jobDurationMillis) {
        this.jobDurationMillis = jobDurationMillis;
    }

    @Override
    public Result execute(Job job) {
        log.info("Executing job {} of type {} with payload: {}", job.id(), job.jobType(), job.payload());
        if (jobDurationMillis > 0) {
            try {
                Thread.sleep(jobDurationMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return new Result(true, null);
    }
}
