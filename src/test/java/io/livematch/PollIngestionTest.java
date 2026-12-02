package io.livematch;

import com.fasterxml.jackson.databind.JsonNode;
import io.livematch.aggregator.config.AggregatorProperties;
import io.livematch.aggregator.poll.ProviderBClient;
import io.livematch.aggregator.poll.ProviderBPoller;
import io.livematch.aggregator.service.IngestionService;
import io.livematch.aggregator.store.MatchStore;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Drives the real mock Provider B (started in-process on a random port) one poll at a time.
 * The mock's default script is call-count driven, so poll N always sees frame N.
 */
class PollIngestionTest extends IntegrationTestBase {

    static final ConfigurableApplicationContext PROVIDER_B = new SpringApplicationBuilder(LiveMatchApplication.class)
            .profiles("provider-b").run("--server.port=0");

    static String providerBUrl() {
        return "http://localhost:" + PROVIDER_B.getEnvironment().getProperty("local.server.port");
    }

    @DynamicPropertySource
    static void providerB(DynamicPropertyRegistry registry) {
        registry.add("aggregator.poll.provider-b-base-url", PollIngestionTest::providerBUrl);
    }

    @AfterAll
    static void stopProviderB() {
        PROVIDER_B.close();
    }

    @Autowired
    ProviderBPoller poller;
    @Autowired
    AggregatorProperties properties;
    @Autowired
    IngestionService ingestion;
    @Autowired
    MatchStore store;
    @Autowired
    Validator validator;

    @BeforeEach
    void rewindMock() {
        RestClient.create(providerBUrl()).post().uri("/provider/admin/reset").retrieve().toBodilessEntity();
    }

    @Test
    @DisplayName("poll timeline: unchanged, newer, new item, 503, gap, stale, late ball, correction")
    void pollTimeline() {
        // poll 1: first score and first ball
        poller.pollOnce();
        assertThat(scoreSummary(score())).isEqualTo("4/0 (0.4)");
        assertThat(score().at("/source/provider").asText()).isEqualTo("provider-b");
        assertThat(commentary().get("items")).hasSize(1);
        JsonNode afterFirstPoll = score();

        // poll 2: identical body -> no new ball, snapshot row not rewritten
        poller.pollOnce();
        assertThat(commentary().get("items")).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM provider_commentary", Integer.class)).isEqualTo(1);
        assertThat(score()).isEqualTo(afterFirstPoll);

        // poll 3: newer score and a new commentary item
        poller.pollOnce();
        assertThat(scoreSummary(score())).isEqualTo("4/1 (0.5)");
        assertThat(sequences()).isEqualTo("100,101");
        JsonNode lastGoodScore = score();
        JsonNode lastGoodCommentary = commentary();

        // poll 4: both endpoints return 503 -> last good state is still served, failure is visible
        poller.pollOnce();
        assertThat(score()).isEqualTo(lastGoodScore);
        assertThat(commentary()).isEqualTo(lastGoodCommentary);
        JsonNode health = get("/matches/" + MATCH + "/providers").get(1);
        assertThat(health.get("provider").asText()).isEqualTo("provider-b");
        assertThat(health.get("poll")).hasSize(2);
        for (JsonNode endpoint : health.get("poll")) {
            assertThat(endpoint.get("consecutiveFailures").asInt()).isEqualTo(1);
            assertThat(endpoint.get("lastError").asText()).contains("503");
        }

        // poll 5: recovered; newer score; sequence 103 arrives while 102 is missing (served immediately)
        poller.pollOnce();
        assertThat(scoreSummary(score())).isEqualTo("10/1 (1.1)");
        assertThat(sequences()).isEqualTo("100,101,103");
        assertThat(get("/matches/" + MATCH + "/providers").at("/1/poll/0/consecutiveFailures").asInt()).isZero();

        // poll 6: stale score (12,1) carrying the most recent asOf loses to stored (13,1);
        //         late ball 102 is inserted in order; ball 101 corrected to revision 2
        poller.pollOnce();
        JsonNode score = score();
        assertThat(scoreSummary(score)).isEqualTo("10/1 (1.1)");
        assertThat(score.at("/source/sequence").asLong()).isEqualTo(13);
        assertThat(sequences()).isEqualTo("100,101,102,103");
        assertThat(commentary().at("/items/1/text").asText()).isEqualTo("Caught behind! Review confirms the edge.");

        // poll 7: score correction (13,2)
        poller.pollOnce();
        assertThat(scoreSummary(score())).isEqualTo("11/1 (1.1)");

        // poll 8: innings break; commentary response is stale (ball 101 back at revision 1) and must not win
        poller.pollOnce();
        assertThat(score().get("status").asText()).isEqualTo("innings_break");
        assertThat(commentary().at("/items/1/revision").asInt()).isEqualTo(2);
        assertThat(commentary().at("/items/1/text").asText()).isEqualTo("Caught behind! Review confirms the edge.");

        // poll 9+: last frame repeats; nothing changes
        JsonNode finalCommentary = commentary();
        poller.pollOnce();
        poller.pollOnce();
        assertThat(commentary()).isEqualTo(finalCommentary);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM provider_commentary", Integer.class)).isEqualTo(4);
    }

    @Test
    @DisplayName("provider unreachable: poll records the failure and the last good state stays readable")
    void providerUnreachable() {
        poller.pollOnce(); // one good poll from the mock
        JsonNode lastGood = score();

        AggregatorProperties.Poll p = properties.poll();
        AggregatorProperties deadProvider = new AggregatorProperties(properties.matches(),
                new AggregatorProperties.Poll(true, p.intervalMs(), "http://localhost:1", 200, 200));
        ProviderBPoller deadPoller = new ProviderBPoller(deadProvider,
                new ProviderBClient(deadProvider, RestClient.builder()), ingestion, store, validator);

        deadPoller.pollOnce();
        deadPoller.pollOnce();

        assertThat(score()).isEqualTo(lastGood);
        assertThat(commentary().get("items")).hasSize(1);
        assertThat(get("/matches/" + MATCH + "/providers").at("/1/poll/0/consecutiveFailures").asInt()).isEqualTo(2);
    }

    private String sequences() {
        StringBuilder sb = new StringBuilder();
        for (JsonNode item : commentary().get("items")) {
            if (!sb.isEmpty()) {
                sb.append(',');
            }
            sb.append(item.get("sequence").asLong());
        }
        return sb.toString();
    }
}
