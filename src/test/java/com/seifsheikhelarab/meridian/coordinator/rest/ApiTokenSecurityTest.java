package com.seifsheikhelarab.meridian.coordinator.rest;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Phase P1 (prod-readiness-plan.md): the HTTP surface is closed by a bearer-token check.
 * Seams: POST /jobs, GET /actuator/prometheus (both guarded), GET /actuator/health (open for
 * upstream health probes).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = {
    "meridian.scan.interval=999999999",
    "meridian.election.interval=999999999",
    "meridian.heartbeat.interval=999999999",
    "meridian.api.token=test-token-123"
})
@SuppressWarnings("resource")
class ApiTokenSecurityTest {

    private static final String BEARER = "Bearer test-token-123";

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
    NamedParameterJdbcTemplate jdbc;

    @org.junit.jupiter.api.BeforeEach
    void cleanUp() {
        jdbc.getJdbcTemplate().execute("TRUNCATE job_executions, jobs");
    }

    @Test
    @DisplayName("POST /jobs without a token is 401")
    void postJobWithoutTokenIsUnauthorized() throws Exception {
        mvc.perform(post("/jobs")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"jobType\":\"ONE_SHOT\",\"payload\":\"{}\"}"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("POST /jobs with a wrong token is 401")
    void postJobWithWrongTokenIsUnauthorized() throws Exception {
        mvc.perform(post("/jobs")
                .header("Authorization", "Bearer not-the-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"jobType\":\"ONE_SHOT\",\"payload\":\"{}\"}"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("POST /jobs with the correct bearer token creates a job")
    void postJobWithCorrectTokenIsCreated() throws Exception {
        mvc.perform(post("/jobs")
                .header("Authorization", BEARER)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"jobType\":\"ONE_SHOT\",\"payload\":\"{}\"}"))
            .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("GET /actuator/health stays open for upstream health probes")
    void healthIsAnonymous() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("GET /actuator/prometheus without a token is 401")
    void prometheusWithoutTokenIsUnauthorized() throws Exception {
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
    }
}
