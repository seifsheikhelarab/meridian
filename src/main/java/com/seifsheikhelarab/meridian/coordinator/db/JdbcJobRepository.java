package com.seifsheikhelarab.meridian.coordinator.db;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

import com.seifsheikhelarab.meridian.common.model.ExecutionStatus;
import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.common.model.JobExecution;
import com.seifsheikhelarab.meridian.common.model.JobStatus;
import com.seifsheikhelarab.meridian.common.model.JobType;

@Repository
@ConditionalOnProperty(name = "meridian.jdbc.enabled", havingValue = "true", matchIfMissing = true)
public class JdbcJobRepository implements JobRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcJobRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void save(Job job) {
        jdbc.update("""
            INSERT INTO jobs (id, job_type, payload, cron_expr, run_at, status, created_at)
            VALUES (:id, :jobType, :payload::jsonb, :cronExpr, :runAt, :status, :createdAt)
            """,
            new MapSqlParameterSource()
                .addValue("id", job.id())
                .addValue("jobType", job.jobType().name())
                .addValue("payload", job.payload())
                .addValue("cronExpr", job.cronExpr())
                .addValue("runAt", ts(job.runAt()))
                .addValue("status", job.status().name())
                .addValue("createdAt", ts(job.createdAt())));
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
    public List<Job> findByStatus(JobStatus status) {
        return jdbc.query("SELECT * FROM jobs WHERE status = :status",
            new MapSqlParameterSource("status", status.name()), new JobRowMapper());
    }

    @Override
    public List<Job> findDueJobs(Instant now, int limit) {
        return jdbc.query("""
            SELECT * FROM jobs
            WHERE run_at <= :now
              AND status = 'SCHEDULED'
            ORDER BY run_at
            LIMIT :limit
            """,
            new MapSqlParameterSource()
                .addValue("now", ts(now))
                .addValue("limit", limit),
            new JobRowMapper());
    }

    @Override
    public void updateStatus(UUID id, JobStatus status) {
        jdbc.update("UPDATE jobs SET status = :status WHERE id = :id",
            new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("status", status.name()));
    }

    @Override
    public void saveExecution(JobExecution execution) {
        jdbc.update("""
            INSERT INTO job_executions (id, job_id, worker_id, attempt,
                                        started_at, finished_at, status, error_message)
            VALUES (:id, :jobId, :workerId, :attempt,
                    :startedAt, :finishedAt, :status, :errorMessage)
            """,
            new MapSqlParameterSource()
                .addValue("id", execution.id())
                .addValue("jobId", execution.jobId())
                .addValue("workerId", execution.workerId())
                .addValue("attempt", execution.attempt())
                .addValue("startedAt", ts(execution.startedAt()))
                .addValue("finishedAt", ts(execution.finishedAt()))
                .addValue("status", execution.status().name())
                .addValue("errorMessage", execution.errorMessage()));
    }

    @Override
    public void updateExecutionStatus(UUID executionId, ExecutionStatus status, Instant finishedAt, String errorMessage) {
        jdbc.update("""
            UPDATE job_executions
            SET status = :status, finished_at = :finishedAt, error_message = :errorMessage
            WHERE id = :id
            """,
            new MapSqlParameterSource()
                .addValue("id", executionId)
                .addValue("status", status.name())
                .addValue("finishedAt", ts(finishedAt))
                .addValue("errorMessage", errorMessage));
    }

    private static Timestamp ts(Instant i) {
        return i != null ? Timestamp.from(i) : null;
    }

    private static class JobRowMapper implements RowMapper<Job> {
        @Override
        public Job mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new Job(
                rs.getObject("id", UUID.class),
                JobType.valueOf(rs.getString("job_type")),
                rs.getString("payload"),
                rs.getString("cron_expr"),
                rs.getObject("run_at", Instant.class),
                JobStatus.valueOf(rs.getString("status")),
                rs.getObject("created_at", Instant.class));
        }
    }
}
