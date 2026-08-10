package com.seifsheikhelarab.meridian.worker.polling;

import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;
import com.seifsheikhelarab.meridian.common.Assignment;
import com.seifsheikhelarab.meridian.common.CompletionReport;
import com.seifsheikhelarab.meridian.common.JobHandler;
import com.seifsheikhelarab.meridian.common.RedisAssignmentSink;
import com.seifsheikhelarab.meridian.common.WorkerIdentity;
import com.seifsheikhelarab.meridian.worker.reporting.CompletionReporter;

/**
 * Worker-side poller (Phase 4): BLPOPs this node's assignment list ({@code assigned:{workerId}}),
 * executes each assignment via the {@link JobHandler}, and reports the terminal result back to the
 * coordinator over HTTP (ADR-0004). One scheduled invocation drains until the list is empty (bounded
 * by {@link #MAX_DRAIN}) so bursts don't lag the poll interval. A handler that throws is reported as
 * a failure — an assignment is never silently dropped.
 */
@Component
@ConditionalOnProperty(name = "meridian.assignment.sink", havingValue = "redis")
public class AssignmentPoller {

    private static final Logger log = LoggerFactory.getLogger(AssignmentPoller.class);
    private static final Duration BLPOP_TIMEOUT = Duration.ofSeconds(1);
    private static final int MAX_DRAIN = 100;
    private static final int MAX_SEEN_OCCURRENCES = 10_000;

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final WorkerIdentity identity;
    private final JobHandler handler;
    private final CompletionReporter reporter;
    private final Clock clock;

    /**
     * Occurrence keys this worker has already completed successfully (ADR-0001). Best-effort,
     * in-memory dedup: a re-delivered assignment whose key is present is acknowledged without
     * re-running the side effect. Failed attempts are removed so genuine retries re-execute.
     * Durable, cross-restart dedup is the destination service's job, keyed on this same value.
     */
    private final Set<UUID> completedOccurrences = ConcurrentHashMap.newKeySet();

    public AssignmentPoller(StringRedisTemplate redis, ObjectMapper mapper, WorkerIdentity identity,
            JobHandler handler, CompletionReporter reporter, Clock clock) {
        this.redis = redis;
        this.mapper = mapper;
        this.identity = identity;
        this.handler = handler;
        this.reporter = reporter;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${meridian.worker.poll-interval-ms:500}",
        initialDelayString = "${meridian.worker.poll-interval-ms:500}")
    public void poll() {
        int drained = 0;
        while (drained < MAX_DRAIN) {
            var raw = redis.opsForList().leftPop(key(), BLPOP_TIMEOUT);
            if (raw == null) {
                break;
            }
            drained++;
            process(raw);
        }
    }

    private void process(String raw) {
        try {
            var assignment = mapper.readValue(raw, Assignment.class);
            var startedAt = clock.instant();
            var key = assignment.occurrenceKey();
            if (key != null && !completedOccurrences.add(key)) {
                log.info("Occurrence {} of job {} already completed in this worker; acknowledging duplicate delivery",
                    key, assignment.job().id());
                reporter.report(assignment.job().id(), new CompletionReport(startedAt, true, null));
                return;
            }
            var result = execute(assignment);
            if (key != null) {
                if (result.success()) {
                    if (completedOccurrences.size() > MAX_SEEN_OCCURRENCES) {
                        completedOccurrences.clear();
                    }
                } else {
                    completedOccurrences.remove(key);
                }
            }
            reporter.report(assignment.job().id(),
                new CompletionReport(startedAt, result.success(), result.errorMessage()));
        } catch (Exception e) {
            log.error("Failed to process assignment: {}", raw, e);
        }
    }

    private JobHandler.Result execute(Assignment assignment) {
        try {
            return handler.execute(assignment.job());
        } catch (Exception e) {
            log.error("Handler threw while executing job {}", assignment.job().id(), e);
            return new JobHandler.Result(false, e.getMessage());
        }
    }

    private String key() {
        return RedisAssignmentSink.KEY_PREFIX + identity.getId();
    }
}
