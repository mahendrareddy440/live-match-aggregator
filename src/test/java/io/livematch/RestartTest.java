package io.livematch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;

import java.util.Map;

import static io.livematch.IntegrationTestBase.MATCH;
import static io.livematch.IntegrationTestBase.ball;
import static io.livematch.IntegrationTestBase.event;
import static io.livematch.IntegrationTestBase.snap;
import static org.assertj.core.api.Assertions.assertThat;

/** Stops the aggregator and starts a fresh process (new Spring context) against the same database. */
class RestartTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    @DisplayName("restart against the same database: score, status, commentary and the dedup ledger survive")
    void restart() throws Exception {
        JsonNode scoreBefore;
        JsonNode commentaryBefore;
        Map<String, Object> d2 = event("d2", snap(2, 1, "innings_break", 4, 1, "0.5"), ball("b2", 2, 1, "out"));

        try (ConfigurableApplicationContext first = startAggregator()) {
            IntegrationTestBase.truncate(first.getBean(JdbcTemplate.class));
            RestClient client = client(first);
            post(client, event("d1", snap(1, 1, 4, 0, "0.4"), ball("b1", 1, 1, "four")));
            post(client, d2);
            post(client, event("d3", null, ball("b1", 1, 2, "four, corrected")));
            scoreBefore = get(client, "/matches/" + MATCH + "/score");
            commentaryBefore = get(client, "/matches/" + MATCH + "/commentary");
        }

        try (ConfigurableApplicationContext second = startAggregator()) {
            RestClient client = client(second);
            JsonNode scoreAfter = get(client, "/matches/" + MATCH + "/score");
            JsonNode commentaryAfter = get(client, "/matches/" + MATCH + "/commentary");

            assertThat(scoreAfter).isEqualTo(scoreBefore);
            assertThat(commentaryAfter).isEqualTo(commentaryBefore);
            assertThat(scoreAfter.get("status").asText()).isEqualTo("innings_break");
            assertThat(commentaryAfter.at("/items/0/text").asText()).isEqualTo("four, corrected");

            // A provider retrying a delivery that was committed before the restart is still a duplicate.
            assertThat(post(client, d2).get("result").asText()).isEqualTo("duplicate");
        }
    }

    private static ConfigurableApplicationContext startAggregator() {
        var pg = IntegrationTestBase.POSTGRES;
        // Command-line args, not builder.properties(): those are defaults that the profile YAML would override.
        return new SpringApplicationBuilder(LiveMatchApplication.class)
                .profiles("aggregator")
                .run("--server.port=0", "--aggregator.poll.enabled=false",
                        "--spring.datasource.url=" + pg.getJdbcUrl(),
                        "--spring.datasource.username=" + pg.getUsername(),
                        "--spring.datasource.password=" + pg.getPassword());
    }

    private static RestClient client(ConfigurableApplicationContext ctx) {
        return RestClient.create("http://localhost:" + ctx.getEnvironment().getProperty("local.server.port"));
    }

    private JsonNode post(RestClient client, Map<String, Object> body) throws Exception {
        String response = client.post().uri("/webhooks/provider-a").contentType(MediaType.APPLICATION_JSON)
                .body(body).retrieve().body(String.class);
        return mapper.readTree(response);
    }

    private JsonNode get(RestClient client, String path) throws Exception {
        return mapper.readTree(client.get().uri(path).retrieve().body(String.class));
    }
}
