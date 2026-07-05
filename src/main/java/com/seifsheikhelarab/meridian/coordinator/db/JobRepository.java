package com.seifsheikhelarab.meridian.coordinator.db;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.seifsheikhelarab.meridian.common.model.ExecutionStatus;
import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.common.model.JobExecution;
import com.seifsheikhelarab.meridian.common.model.JobStatus;

public interface JobRepository {

    void save(Job job);

    Optional<Job> findById(UUID id);

    List<Job> findAll();

    List<Job> findByStatus(JobStatus status);

    List<Job> findDueJobs(Instant now, int limit);

    void updateStatus(UUID id, JobStatus status);

    void saveExecution(JobExecution execution);

    void updateExecutionStatus(UUID executionId, ExecutionStatus status, Instant finishedAt, String errorMessage);
}
