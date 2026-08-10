package com.seifsheikhelarab.meridian.coordinator.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.ObjectMapper;
import com.seifsheikhelarab.meridian.common.CompletionReport;
import com.seifsheikhelarab.meridian.common.model.ExecutionStatus;
import com.seifsheikhelarab.meridian.common.model.Job;
import com.seifsheikhelarab.meridian.common.model.JobExecution;
import com.seifsheikhelarab.meridian.common.model.JobStatus;
import com.seifsheikhelarab.meridian.common.model.JobType;
import com.seifsheikhelarab.meridian.coordinator.db.JobRepository;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = {
    "meridian.scan.interval=999999999",
    "meridian.election.interval=999999999",
    "meridian.heartbeat.interval=999999999"
})
@SuppressWarnings("resource")
class JobCompletionControllerTest {

    private static final Instant NOW = Instant.parse("2026-08-09T10:00:00Z");

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17")
        .withDatabaseName("meridian")
        .withUsername("meridian")
        .withPassword("meridian");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
        .withExposedPorts(6379);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
        r.add("spring.data.redis.host", redis::getHost);
        r.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    JobRepository jobs;

    @Autowired
    NamedParameterJdbcTemplate jdbc;

    @Autowired
    ObjectMapper mapper;

    @BeforeEach
    void cleanUp() {
        jdbc.getJdbcTemplate().execute("TRUNCATE job_executions, jobs");
    }

    @Test
    @DisplayName("A completion report for a CLAIMED job writes the execution row and completes it")
    void completionCompletesTheJob() throws Exception {
        var job = saveAndClaim();

        mvc.perform(post("/jobs/{id}/completions", job.id())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new CompletionReport(NOW.minusSeconds(1), true, null))))
            .andExpect(status().isNoContent());

        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.COMPLETED);
        var execution = executions(job.id()).getFirst();
        assertThat(execution.status()).isEqualTo(ExecutionStatus.COMPLETED);
        assertThat(execution.attempt()).isEqualTo(1);
        assertThat(execution.startedAt()).isEqualTo(NOW.minusSeconds(1));
        assertThat(execution.occurrenceKey()).isEqualTo(job.occurrenceKey());
    }

    @Test
    @DisplayName("A duplicate report is rejected with 409 once the job left CLAIMED")
    void duplicateReportIsRejected() throws Exception {
        var job = saveAndClaim();
        var body = json(new CompletionReport(NOW.minusSeconds(1), true, null));

        mvc.perform(post("/jobs/{id}/completions", job.id()).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isNoContent());
        mvc.perform(post("/jobs/{id}/completions", job.id()).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isConflict());

        assertThat(executions(job.id())).hasSize(1);
    }

    @Test
    @DisplayName("A report for a job that was never claimed is rejected with 409")
    void reportForUnclaimedJobIsRejected() throws Exception {
        var job = newJob();
        jobs.save(job);

        mvc.perform(post("/jobs/{id}/completions", job.id())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new CompletionReport(NOW.minusSeconds(1), true, null))))
            .andExpect(status().isConflict());

        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.SCHEDULED);
    }

    @Test
    @DisplayName("A failed report schedules a retry (ADR-0003)")
    void failedReportSchedulesRetry() throws Exception {
        var job = saveAndClaim();

        mvc.perform(post("/jobs/{id}/completions", job.id())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new CompletionReport(NOW.minusSeconds(1), false, "boom"))))
            .andExpect(status().isNoContent());

        var after = jobs.findById(job.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(JobStatus.SCHEDULED);
        assertThat(after.attempt()).isEqualTo(1);
        assertThat(after.nextAttemptAt()).isNotNull();
        var execution = executions(job.id()).getFirst();
        assertThat(execution.status()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(execution.errorMessage()).isEqualTo("boom");
    }

    @Test
    @DisplayName("A report for an unknown job is 404")
    void reportForUnknownJobIsNotFound() throws Exception {
        mvc.perform(post("/jobs/{id}/completions", UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(new CompletionReport(NOW.minusSeconds(1), true, null))))
            .andExpect(status().isNotFound());
    }

    private Job saveAndClaim() {
        var job = newJob();
        jobs.save(job);
        return jobs.claimDue(NOW, 10).getFirst();
    }

    private Job newJob() {
        return new Job(UUID.randomUUID(), JobType.ONE_SHOT, "{}", null,
            NOW.minusSeconds(1), JobStatus.SCHEDULED, NOW.minusSeconds(60), 3, 0, null, null);
    }

    private String json(CompletionReport report) throws Exception {
        return mapper.writeValueAsString(report);
    }

    private List<JobExecution> executions(UUID jobId) {
        return jdbc.query("""
            SELECT id, job_id, worker_id, attempt, started_at, finished_at, status, error_message, occurrence_key
            FROM job_executions WHERE job_id = :jobId
            """,
            new MapSqlParameterSource("jobId", jobId),
            (rs, rowNum) -> new JobExecution(
                rs.getObject("id", UUID.class),
                rs.getObject("job_id", UUID.class),
                rs.getObject("worker_id", UUID.class),
                rs.getInt("attempt"),
                rs.getTimestamp("started_at") != null ? rs.getTimestamp("started_at").toInstant() : null,
                rs.getTimestamp("finished_at") != null ? rs.getTimestamp("finished_at").toInstant() : null,
                ExecutionStatus.valueOf(rs.getString("status")),
                rs.getString("error_message"),
                rs.getObject("occurrence_key", UUID.class)));
    }
}
