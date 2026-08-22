package com.seifsheikhelarab.meridian.worker.reporting;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.seifsheikhelarab.meridian.common.CompletionReport;

/**
 * Worker-side reporter (ADR-0004): POSTs a terminal {@link CompletionReport} for a job to the
 * coordinator's {@code POST /jobs/{id}/completions}. {@code meridian.coordinator.base-url} is a
 * comma-separated candidate list (P3 HA): each report starts at the next candidate and moves to
 * the following one on connect failure, so reports survive any single coordinator dying.
 * Transient failures are retried with bounded backoff; a {@code 409} means the report was
 * already recorded and is dropped silently. After the final failed attempt the report is
 * dropped — the job stays CLAIMED until the Phase 5 reaper reclaims it.
 */
@Component
@ConditionalOnProperty(name = "meridian.assignment.sink", havingValue = "redis")
public class CompletionReporter {

    private static final Logger log = LoggerFactory.getLogger(CompletionReporter.class);
    private static final int MAX_ATTEMPTS = 3;

    private final List<RestClient> restClients;
    private final AtomicInteger cursor = new AtomicInteger();

    public CompletionReporter(@Value("${meridian.coordinator.base-url:http://localhost:8080}") String baseUrls,
            @Value("${meridian.api.token:}") String apiToken) {
        this.restClients = Arrays.stream(baseUrls.split(","))
            .map(String::trim)
            .filter(url -> !url.isEmpty())
            .map(url -> RestClient.builder()
                .baseUrl(url)
                .requestInterceptor((request, body, execution) -> {
                    if (!apiToken.isBlank()) {
                        request.getHeaders().setBearerAuth(apiToken);
                    }
                    return execution.execute(request, body);
                })
                .build())
            .toList();
        if (restClients.isEmpty()) {
            throw new IllegalArgumentException("meridian.coordinator.base-url has no usable entries");
        }
    }

    /** Returns true when the coordinator accepted the report (or had already recorded it). */
    public boolean report(UUID jobId, CompletionReport report) {
        int start = Math.floorMod(cursor.getAndIncrement(), restClients.size());
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            var restClient = restClients.get(Math.floorMod(start + attempt - 1, restClients.size()));
            try {
                restClient.post()
                    .uri("/jobs/{id}/completions", jobId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(report)
                    .retrieve()
                    .toBodilessEntity();
                return true;
            } catch (HttpClientErrorException e) {
                if (e.getStatusCode().value() == 409) {
                    log.info("Completion for job {} already recorded; dropping duplicate", jobId);
                    return true;
                }
                log.warn("Coordinator rejected completion for job {}: {}", jobId, e.getStatusCode());
                return false;
            } catch (RestClientException e) {
                log.warn("Reporting completion for job {} failed (attempt {}/{})", jobId, attempt, MAX_ATTEMPTS, e);
                if (attempt == MAX_ATTEMPTS) {
                    return false;
                }
                sleep(attempt * 250L);
            }
        }
        return false;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
