package com.seifsheikhelarab.meridian.coordinator.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.seifsheikhelarab.meridian.common.model.Job;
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
class JobControllerTest {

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
    @DisplayName("POST /jobs creates a SCHEDULED job and points Location at it")
    void createPersistsTheJob() throws Exception {
        var location = mvc.perform(post("/jobs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(JobType.ONE_SHOT, "{\"url\":\"https://example.com\"}", 5)))
            .andExpect(status().isCreated())
            .andExpect(header().string("Location", startsWith("/jobs/")))
            .andReturn().getResponse().getHeader("Location");
        var id = UUID.fromString(location.substring("/jobs/".length()));

        var body = mvc.perform(get("/jobs/{id}", id))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        var job = mapper.readValue(body, Job.class);

        assertThat(job.id()).isEqualTo(id);
        assertThat(job.jobType()).isEqualTo(JobType.ONE_SHOT);
        // Postgres jsonb normalizes formatting, so compare parsed rather than raw text.
        assertThat(mapper.readTree(job.payload()).get("url").asString()).isEqualTo("https://example.com");
        assertThat(job.maxRetries()).isEqualTo(5);
        assertThat(job.attempt()).isZero();
        assertThat(job.status()).isEqualTo(JobStatus.SCHEDULED);
    }

    @Test
    @DisplayName("POST /jobs rejects a negative maxRetries with 400 and persists nothing")
    void createRejectsNegativeMaxRetries() throws Exception {
        mvc.perform(post("/jobs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(JobType.ONE_SHOT, "{}", -1)))
            .andExpect(status().isBadRequest());

        assertThat(jobs.findAll()).isEmpty();
    }

    @Test
    @DisplayName("POST /jobs rejects a missing jobType with 400 and persists nothing")
    void createRejectsMissingJobType() throws Exception {
        mvc.perform(post("/jobs")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"payload\":\"{}\"}"))
            .andExpect(status().isBadRequest());

        assertThat(jobs.findAll()).isEmpty();
    }

    @Test
    @DisplayName("POST /jobs rejects an unknown jobType with 400")
    void createRejectsUnknownJobType() throws Exception {
        mvc.perform(post("/jobs")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"jobType\":\"BOGUS\",\"payload\":\"{}\"}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /jobs rejects a malformed JSON body with 400")
    void createRejectsMalformedJson() throws Exception {
        mvc.perform(post("/jobs")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{not json"))
            .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /jobs accepts an omitted maxRetries (system default) and zero retries")
    void createAcceptsNullAndZeroMaxRetries() throws Exception {
        mvc.perform(post("/jobs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(JobType.ONE_SHOT, "{}", null)))
            .andExpect(status().isCreated());
        mvc.perform(post("/jobs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(JobType.ONE_SHOT, "{}", 0)))
            .andExpect(status().isCreated());

        // Omitted stays null in the DB (the system default applies at retry-evaluation time);
        // an explicit 0 is persisted as-is.
        assertThat(jobs.findAll()).extracting(job -> job.maxRetries()).containsExactlyInAnyOrder(null, 0);
    }

    @Test
    @DisplayName("GET /jobs lists created jobs newest first")
    void listReturnsCreatedJobs() throws Exception {
        mvc.perform(post("/jobs").contentType(MediaType.APPLICATION_JSON).content(body(JobType.ONE_SHOT, "{}", 3)))
            .andExpect(status().isCreated());
        mvc.perform(post("/jobs").contentType(MediaType.APPLICATION_JSON).content(body(JobType.ONE_SHOT, "{}", 3)))
            .andExpect(status().isCreated());

        var body = mvc.perform(get("/jobs"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        var listed = mapper.readValue(body, new TypeReference<java.util.List<Job>>() {});
        assertThat(listed).hasSize(2);
        assertThat(listed.get(0).createdAt()).isAfterOrEqualTo(listed.get(1).createdAt());
    }

    @Test
    @DisplayName("GET /jobs/{id} for an unknown id is 404")
    void getUnknownJobIsNotFound() throws Exception {
        mvc.perform(get("/jobs/{id}", UUID.randomUUID()))
            .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("POST /jobs/{id}/requeue requeues DEAD_LETTER and 409s everything else")
    void requeueIsOnlyForDeadLettered() throws Exception {
        var deadId = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO jobs (id, job_type, payload, status, created_at, attempt, max_retries)
            VALUES (:id, 'ONE_SHOT', '{}', 'DEAD_LETTER', :now, 3, 3)
            """, new MapSqlParameterSource().addValue("id", deadId).addValue("now", java.sql.Timestamp.from(Instant.now())));
        var liveId = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO jobs (id, job_type, payload, status, created_at, attempt, max_retries)
            VALUES (:id, 'ONE_SHOT', '{}', 'SCHEDULED', :now, 0, 3)
            """, new MapSqlParameterSource().addValue("id", liveId).addValue("now", java.sql.Timestamp.from(Instant.now())));

        mvc.perform(post("/jobs/{id}/requeue", deadId)).andExpect(status().isNoContent());
        assertThat(jobs.findById(deadId).orElseThrow().status()).isEqualTo(JobStatus.SCHEDULED);

        mvc.perform(post("/jobs/{id}/requeue", liveId)).andExpect(status().isConflict());
        mvc.perform(post("/jobs/{id}/requeue", UUID.randomUUID())).andExpect(status().isConflict());
    }

    private String body(JobType type, String payload, Integer maxRetries) throws Exception {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("jobType", type.name());
        map.put("payload", payload);
        if (maxRetries != null) {
            map.put("maxRetries", maxRetries);
        }
        return mapper.writeValueAsString(map);
    }
}
