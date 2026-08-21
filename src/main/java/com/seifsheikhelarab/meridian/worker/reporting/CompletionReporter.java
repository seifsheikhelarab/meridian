package com.seifsheikhelarab.meridian.worker.reporting;

import java.util.UUID;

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
 * coordinator's {@code POST /jobs/{id}/completions}. Transient failures (network, 5xx) are retried
 * with bounded backoff; a {@code 409} means the report was already recorded and is dropped silently.
 * After the final failed attempt the report is dropped — the job stays CLAIMED until the Phase 5
 * reaper reclaims it.
 */
@Component
@ConditionalOnProperty(name = "meridian.assignment.sink", havingValue = "redis")
public class CompletionReporter {

    private static final Logger log = LoggerFactory.getLogger(CompletionReporter.class);
    private static final int MAX_ATTEMPTS = 3;

    private final RestClient restClient;

    public CompletionReporter(@Value("${meridian.coordinator.base-url:http://localhost:8080}") String baseUrl,
            @Value("${meridian.api.token:}") String apiToken) {
        this.restClient = RestClient.builder()
            .baseUrl(baseUrl)
            .requestInterceptor((request, body, execution) -> {
                if (!apiToken.isBlank()) {
                    request.getHeaders().setBearerAuth(apiToken);
                }
                return execution.execute(request, body);
            })
            .build();
    }

    /** Returns true when the coordinator accepted the report (or had already recorded it). */
    public boolean report(UUID jobId, CompletionReport report) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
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
