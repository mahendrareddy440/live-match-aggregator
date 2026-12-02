package io.livematch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Runs the aggregator against a real PostgreSQL in Docker (one container shared by all test classes).
 * Scheduled polling is disabled; poll tests drive {@code ProviderBPoller.pollOnce()} themselves.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "aggregator.poll.enabled=false")
@ActiveProfiles("aggregator")
public abstract class IntegrationTestBase {

    public static final String MATCH = "match-1001";
    public static final String A_MATCH = "a-match-1001";

    public static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("livematch").withUsername("livematch").withPassword("livematch");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    protected TestRestTemplate rest;
    @Autowired
    protected JdbcTemplate jdbc;
    @Autowired
    protected ObjectMapper mapper;

    @BeforeEach
    void cleanProviderData() {
        truncate(jdbc);
    }

    public static void truncate(JdbcTemplate jdbc) {
        jdbc.execute("TRUNCATE provider_snapshot, provider_commentary, push_delivery, poll_status");
    }

    // ------------------------------------------------------------------ HTTP helpers

    protected JsonNode push(Map<String, Object> event) {
        ResponseEntity<String> response = pushRaw(event);
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new AssertionError("webhook returned " + response.getStatusCode() + ": " + response.getBody());
        }
        return json(response.getBody());
    }

    protected ResponseEntity<String> pushRaw(Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.postForEntity("/webhooks/provider-a", new HttpEntity<>(body, headers), String.class);
    }

    protected JsonNode get(String path) {
        ResponseEntity<String> response = rest.getForEntity(path, String.class);
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new AssertionError("GET " + path + " returned " + response.getStatusCode() + ": " + response.getBody());
        }
        return json(response.getBody());
    }

    protected JsonNode score() {
        return get("/matches/" + MATCH + "/score");
    }

    protected JsonNode commentary() {
        return get("/matches/" + MATCH + "/commentary");
    }

    /** "b1:four|b2:out" style summary of the client commentary, for compact assertions. */
    protected String commentarySummary(JsonNode commentary) {
        StringBuilder sb = new StringBuilder();
        for (JsonNode item : commentary.get("items")) {
            if (!sb.isEmpty()) {
                sb.append('|');
            }
            sb.append(item.get("ballId").asText()).append(':').append(item.get("text").asText());
        }
        return sb.toString();
    }

    protected String scoreSummary(JsonNode score) {
        return score.get("runs").asInt() + "/" + score.get("wickets").asInt() + " (" + score.get("overs").asText() + ")";
    }

    protected JsonNode json(String body) {
        try {
            return mapper.readTree(body);
        } catch (Exception e) {
            throw new AssertionError("not JSON: " + body, e);
        }
    }

    // ------------------------------------------------------------------ payload builders

    public static Map<String, Object> event(String deliveryId, Map<String, Object> snapshot, Map<String, Object> commentary) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("provider", "provider-a");
        e.put("deliveryId", deliveryId);
        e.put("occurredAt", "2026-10-22T14:03:11.000Z");
        e.put("providerMatchId", A_MATCH);
        if (snapshot != null) {
            e.put("snapshot", snapshot);
        }
        if (commentary != null) {
            e.put("commentary", commentary);
        }
        return e;
    }

    public static Map<String, Object> snap(long sequence, int revision, int runs, int wickets, String overs) {
        return snap(sequence, revision, "live", runs, wickets, overs);
    }

    public static Map<String, Object> snap(long sequence, int revision, String status, int runs, int wickets, String overs) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("sequence", sequence);
        s.put("revision", revision);
        s.put("status", status);
        s.put("innings", 1);
        s.put("runs", runs);
        s.put("wickets", wickets);
        s.put("overs", overs);
        return s;
    }

    public static Map<String, Object> ball(String ballId, long sequence, int revision, String text) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("ballId", ballId);
        b.put("sequence", sequence);
        b.put("revision", revision);
        b.put("innings", 1);
        b.put("over", 0);
        b.put("ball", (int) sequence);
        b.put("text", text);
        return b;
    }
}
