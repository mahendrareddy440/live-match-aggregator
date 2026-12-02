package io.livematch;

import com.fasterxml.jackson.databind.JsonNode;
import io.livematch.mock.providera.PushScenarioRunner;
import io.livematch.mock.providera.PushScenarioRunner.StepResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** End to end: the real Provider A generator replays its default scenario over HTTP into the aggregator. */
class ProviderAScenarioTest extends IntegrationTestBase {

    @LocalServerPort
    int port;

    @Test
    @DisplayName("worked-example scenario: every step gets the expected outcome, and a full replay is all duplicates")
    void generatorScenario() throws Exception {
        PushScenarioRunner runner = new PushScenarioRunner(mapper, 3, 0);
        JsonNode scenario = runner.load("worked-example");
        String url = "http://localhost:" + port + "/webhooks/provider-a";

        List<StepResult> results = runner.run(scenario, url);

        assertThat(results).hasSize(9).allMatch(r -> r.httpStatus() == 200);
        assertThat(outcome(results.get(0))).isEqualTo("accepted snapshot=applied commentary=applied");
        assertThat(outcome(results.get(2))).isEqualTo("duplicate");                                          // d2 retry
        assertThat(outcome(results.get(4))).isEqualTo("accepted snapshot=ignored_not_newer commentary=applied"); // late d3
        assertThat(outcome(results.get(5))).isEqualTo("accepted snapshot=ignored_not_newer commentary=applied"); // b2 rev 2
        assertThat(outcome(results.get(6))).isEqualTo("accepted snapshot=applied commentary=absent");            // (4,2)
        assertThat(outcome(results.get(8))).isEqualTo("accepted snapshot=absent commentary=ignored_not_newer");  // b2 rev 1 late

        JsonNode score = score();
        assertThat(scoreSummary(score)).isEqualTo("11/1 (1.1)");
        assertThat(score.get("status").asText()).isEqualTo("innings_break");
        assertThat(commentarySummary(commentary())).isEqualTo(
                "b1:four|b2:out, review stays out|b3:edged, four through the slips|b4:pulled for six");

        JsonNode scoreBeforeReplay = score();
        List<StepResult> replay = runner.run(scenario, url);
        assertThat(replay).allMatch(r -> outcome(r).equals("duplicate"));
        assertThat(score()).isEqualTo(scoreBeforeReplay);
    }

    private String outcome(StepResult r) {
        JsonNode body = json(r.responseBody());
        String result = body.get("result").asText();
        if (result.equals("duplicate")) {
            return result;
        }
        return result + " snapshot=" + body.get("snapshot").asText() + " commentary=" + body.get("commentary").asText();
    }
}
