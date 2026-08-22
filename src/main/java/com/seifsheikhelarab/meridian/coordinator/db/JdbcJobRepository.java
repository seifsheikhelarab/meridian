package com.seifsheikhelarab.meridian.coordinator.db;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.seifsheikhelarab.meridian.common.JobHandler;
import com.seifsheikhelarab.meridian.common.WorkerIdentity;
import com.seifsheikhelarab.meridian.common.model.ExecutionStatus;
import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.common.model.JobExecution;
import com.seifsheikhelarab.meridian.common.model.JobStatus;
import com.seifsheikhelarab.meridian.common.model.JobType;
import com.seifsheikhelarab.meridian.coordinator.metrics.MeridianMetrics;
import com.seifsheikhelarab.meridian.coordinator.retry.RetryPolicy;

@Repository
public class JdbcJobRepository implements JobRepository {

    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private final WorkerIdentity identity;
    private final RetryPolicy retryPolicy;
    private final MeridianMetrics metrics;

    public JdbcJobRepository(NamedParameterJdbcTemplate jdbc, Clock clock, WorkerIdentity identity,
            RetryPolicy retryPolicy, MeridianMetrics metrics) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.identity = identity;
        this.retryPolicy = retryPolicy;
        this.metrics = metrics;
    }

    @Override
    public void save(Job job) {
        jdbc.update("""
            INSERT INTO jobs (id, job_type, payload, cron_expr, run_at, status, created_at, max_retries)
            VALUES (:id, :jobType, :payload::jsonb, :cronExpr, :runAt, :status, :createdAt, :maxRetries)
            """,
            new MapSqlParameterSource()
                .addValue("id", job.id())
                .addValue("jobType", job.jobType().name())
                .addValue("payload", job.payload())
                .addValue("cronExpr", job.cronExpr())
                .addValue("runAt", ts(job.runAt()))
                .addValue("status", job.status().name())
                .addValue("createdAt", ts(job.createdAt()))
                .addValue("maxRetries", job.maxRetries()));
    }

    @Override
    public Optional<Job> findById(UUID id) {
        var rows = jdbc.query("SELECT * FROM jobs WHERE id = :id",
            new MapSqlParameterSource("id", id), new JobRowMapper());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    @Override
    public List<Job> findAll() {
        return jdbc.query("SELECT * FROM jobs ORDER BY created_at DESC", new JobRowMapper());
    }

    @Override
    public List<Job> claimDue(Instant now, int limit) {
        return jdbc.query("""
            UPDATE jobs
            SET status = 'CLAIMED',
                claimed_at = :now,
                occurrence_key = COALESCE(occurrence_key, gen_random_uuid())
            WHERE id IN (
                SELECT id FROM jobs
                WHERE status = 'SCHEDULED'
                  AND ((attempt = 0 AND (run_at IS NULL OR run_at <= :now)) OR (attempt > 0 AND next_attempt_at <= :now))
                ORDER BY COALESCE(next_attempt_at, run_at)
                LIMIT :limit
                FOR UPDATE SKIP LOCKED
            )
            RETURNING *
            """,
            new MapSqlParameterSource()
                .addValue("now", ts(now))
                .addValue("limit", limit),
            new JobRowMapper());
    }

    @Override
    public void recordDelivery(UUID jobId, UUID workerId) {
        jdbc.update("""
            UPDATE jobs SET worker_id = :workerId
            WHERE id = :jobId AND status = 'CLAIMED'
            """,
            new MapSqlParameterSource()
                .addValue("jobId", jobId)
                .addValue("workerId", workerId));
    }

    @Override
    public int reclaimStuckClaims(Instant cutoff, int limit, Collection<UUID> liveWorkers) {
        // An empty fleet means every worker is dead, so every stale claim is reclaimable; Spring
        // cannot render an empty IN list, so substitute TRUE.
        var workerClause = liveWorkers.isEmpty()
            ? "TRUE"
            : "(worker_id IS NULL OR worker_id NOT IN (:liveWorkers))";
        return jdbc.update("""
            UPDATE jobs
            SET status = 'SCHEDULED', claimed_at = NULL, worker_id = NULL
            WHERE id IN (
                SELECT id FROM jobs
                WHERE status = 'CLAIMED' AND claimed_at < :cutoff
                  AND %s
                ORDER BY claimed_at
                LIMIT :limit
                FOR UPDATE SKIP LOCKED
            )
            """.formatted(workerClause),
            new MapSqlParameterSource()
                .addValue("cutoff", ts(cutoff))
                .addValue("liveWorkers", liveWorkers)
                .addValue("limit", limit));
    }

    @Override
    @Transactional
    public void recordCompletion(Job job, JobHandler.Result result, Instant startedAt) {
        // The claim holder recorded by recordDelivery is the worker that actually ran the job;
        // in-process mode never records a delivery, so fall back to this node's own identity.
        RowMapper<AttemptHolder> holderMapper = (rs, n) ->
            new AttemptHolder(rs.getInt("attempt"), rs.getObject("worker_id", UUID.class));
        var holder = jdbc.queryForObject("""
            UPDATE jobs SET attempt = attempt + 1 WHERE id = :id RETURNING attempt, worker_id
            """,
            new MapSqlParameterSource("id", job.id()), holderMapper);

        var finishedAt = clock.instant();
        var execution = new JobExecution(
            UUID.randomUUID(),
            job.id(),
            holder.workerId() != null ? holder.workerId() : identity.getId(),
            holder.attempt(),
            startedAt,
            finishedAt,
            result.success() ? ExecutionStatus.COMPLETED : ExecutionStatus.FAILED,
            result.errorMessage(),
            job.occurrenceKey());
        jdbc.update("""
            INSERT INTO job_executions (id, job_id, worker_id, attempt,
                                        started_at, finished_at, status, error_message, occurrence_key)
            VALUES (:id, :jobId, :workerId, :attempt,
                    :startedAt, :finishedAt, :status, :errorMessage, :occurrenceKey)
            """,
            new MapSqlParameterSource()
                .addValue("id", execution.id())
                .addValue("jobId", execution.jobId())
                .addValue("workerId", execution.workerId())
                .addValue("attempt", execution.attempt())
                .addValue("startedAt", ts(execution.startedAt()))
                .addValue("finishedAt", ts(execution.finishedAt()))
                .addValue("status", execution.status().name())
                .addValue("errorMessage", execution.errorMessage())
                .addValue("occurrenceKey", execution.occurrenceKey()));

        if (result.success()) {
            jdbc.update("""
                UPDATE jobs SET status = 'COMPLETED', next_attempt_at = NULL, claimed_at = NULL
                WHERE id = :id
                """,
                new MapSqlParameterSource("id", job.id()));
            metrics.jobsCompleted.increment();
        } else if (retryPolicy.isExhausted(holder.attempt(), job.maxRetries())) {
            metrics.jobsFailed.increment();
            metrics.jobsDeadLettered.increment();
            jdbc.update("""
                UPDATE jobs SET status = 'DEAD_LETTER', next_attempt_at = NULL, claimed_at = NULL
                WHERE id = :id
                """,
                new MapSqlParameterSource("id", job.id()));
        } else {
            jdbc.update("""
                UPDATE jobs SET status = 'SCHEDULED', next_attempt_at = :nextAttemptAt, claimed_at = NULL
                WHERE id = :id
                """,
                new MapSqlParameterSource("id", job.id())
                    .addValue("nextAttemptAt", ts(retryPolicy.nextAttemptAt(holder.attempt(), finishedAt))));
            metrics.jobsFailed.increment();
        }
    }

    @Override
    public boolean requeueDeadLettered(UUID jobId) {
        return jdbc.update("""
            UPDATE jobs
            SET status = 'SCHEDULED', claimed_at = NULL, worker_id = NULL, next_attempt_at = NULL
            WHERE id = :jobId AND status = 'DEAD_LETTER'
            """,
            new MapSqlParameterSource("jobId", jobId)) == 1;
    }

    private record AttemptHolder(int attempt, UUID workerId) {}

    private static Timestamp ts(Instant i) {
        return i != null ? Timestamp.from(i) : null;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var ts = rs.getTimestamp(column);
        return ts != null ? ts.toInstant() : null;
    }

    private static class JobRowMapper implements RowMapper<Job> {
        @Override
        public Job mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new Job(
                rs.getObject("id", UUID.class),
                JobType.valueOf(rs.getString("job_type")),
                rs.getString("payload"),
                rs.getString("cron_expr"),
                instant(rs, "run_at"),
                JobStatus.valueOf(rs.getString("status")),
                instant(rs, "created_at"),
                rs.getObject("max_retries", Integer.class),
                rs.getInt("attempt"),
                instant(rs, "next_attempt_at"),
                rs.getObject("occurrence_key", UUID.class));
        }
    }
}
