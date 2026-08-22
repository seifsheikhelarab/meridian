package com.seifsheikhelarab.meridian.coordinator.rest;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.seifsheikhelarab.meridian.common.CompletionReport;
import com.seifsheikhelarab.meridian.common.JobHandler;
import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.common.model.JobStatus;
import com.seifsheikhelarab.meridian.common.model.JobType;
import com.seifsheikhelarab.meridian.coordinator.db.JobRepository;

@RestController
@RequestMapping("/jobs")
public class JobController {

    private final JobRepository jobs;

    public JobController(JobRepository jobs) {
        this.jobs = jobs;
    }

    @PostMapping
    public ResponseEntity<Void> create(@RequestBody CreateJobRequest request) {
        // Contract violations are rejected rather than persisted (see docs/api.md): a missing
        // jobType would otherwise NPE below, and null maxRetries = system default while any
        // negative value is invalid.
        if (request.jobType() == null || (request.maxRetries() != null && request.maxRetries() < 0)) {
            return ResponseEntity.badRequest().build();
        }
        var id = UUID.randomUUID();
        var now = Instant.now();
        var job = new Job(id, request.jobType(), request.payload(), request.cronExpr(),
            request.runAt(), JobStatus.SCHEDULED, now, request.maxRetries(), 0, null, null);
        jobs.save(job);
        return ResponseEntity.created(URI.create("/jobs/" + id)).build();
    }

    /**
     * Worker-reported terminal result (ADR-0004). Only accepted for a CLAIMED job — the guard makes
     * a retried duplicate report harmless (it gets 409 once the status has flipped). Destination-side
     * idempotency for re-delivered assignments is handled by the occurrence key (ADR-0001).
     */
    @PostMapping("/{id}/completions")
    public ResponseEntity<Void> complete(@PathVariable UUID id, @RequestBody CompletionReport report) {
        var job = jobs.findById(id).orElse(null);
        if (job == null) {
            return ResponseEntity.notFound().build();
        }
        if (job.status() != JobStatus.CLAIMED) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }
        jobs.recordCompletion(job, new JobHandler.Result(report.success(), report.errorMessage()), report.startedAt());
        return ResponseEntity.noContent().build();
    }

    /**
     * Operator requeue (prod-readiness-plan.md P5): gives a DEAD_LETTER job its budget back.
     * Only DEAD_LETTER is requeueable — anything else is a 409, so a requeued job can never be
     * double-scheduled by a racing operator retry (the status flip makes the second call 409).
     */
    @PostMapping("/{id}/requeue")
    public ResponseEntity<Void> requeue(@PathVariable UUID id) {
        return jobs.requeueDeadLettered(id)
            ? ResponseEntity.noContent().build()
            : ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    @GetMapping("/{id}")
    public ResponseEntity<Job> get(@PathVariable UUID id) {
        return jobs.findById(id)
            .map(ResponseEntity::ok)
            .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping
    public List<Job> list() {
        return jobs.findAll();
    }

    record CreateJobRequest(
        JobType jobType,
        String payload,
        String cronExpr,
        Instant runAt,
        Integer maxRetries
    ) {}
}
