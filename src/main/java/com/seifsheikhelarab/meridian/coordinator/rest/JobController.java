package com.seifsheikhelarab.meridian.coordinator.rest;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.RestController;

import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.common.model.JobStatus;
import com.seifsheikhelarab.meridian.common.model.JobType;
import com.seifsheikhelarab.meridian.coordinator.db.JobRepository;

@RestController
@ConditionalOnProperty(name = "meridian.jdbc.enabled", havingValue = "true", matchIfMissing = true)
@RequestMapping("/jobs")
public class JobController {

    private final JobRepository jobs;

    public JobController(JobRepository jobs) {
        this.jobs = jobs;
    }

    @PostMapping
    public ResponseEntity<Void> create(@RequestBody CreateJobRequest request) {
        var id = UUID.randomUUID();
        var now = Instant.now();
        var status = request.jobType() == JobType.ONE_SHOT ? JobStatus.SCHEDULED : JobStatus.SCHEDULED;
        var job = new Job(id, request.jobType(), request.payload(), request.cronExpr(),
            request.runAt(), status, now);
        jobs.save(job);
        return ResponseEntity.created(URI.create("/jobs/" + id)).build();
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
        Instant runAt
    ) {}
}
