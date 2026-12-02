package io.livematch;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PushIngestionTest extends IntegrationTestBase {

    @Test
    @DisplayName("ordered ingestion: each newer snapshot replaces the score, balls accumulate in sequence order")
    void orderedIngestion() {
        JsonNode r1 = push(event("d1", snap(1, 1, 4, 0, "0.4"), ball("b1", 1, 1, "four")));
        assertThat(r1.get("result").asText()).isEqualTo("accepted");
        assertThat(r1.get("snapshot").asText()).isEqualTo("applied");
        assertThat(r1.get("commentary").asText()).isEqualTo("applied");
        assertThat(scoreSummary(score())).isEqualTo("4/0 (0.4)");

        push(event("d2", snap(2, 1, 4, 1, "0.5"), ball("b2", 2, 1, "out")));

        JsonNode score = score();
        assertThat(scoreSummary(score)).isEqualTo("4/1 (0.5)");
        assertThat(score.get("status").asText()).isEqualTo("live");
        assertThat(score.get("innings").asInt()).isEqualTo(1);
        assertThat(score.at("/source/provider").asText()).isEqualTo("provider-a");
        assertThat(score.at("/source/sequence").asLong()).isEqualTo(2);
        assertThat(commentarySummary(commentary())).isEqualTo("b1:four|b2:out");
    }

    @Test
    @DisplayName("duplicate push delivery: the same deliveryId again leaves stored state unchanged")
    void duplicateDelivery() {
        push(event("d1", snap(1, 1, 4, 0, "0.4"), ball("b1", 1, 1, "four")));
        Map<String, Object> d2 = event("d2", snap(2, 1, 4, 1, "0.5"), ball("b2", 2, 1, "out"));
        push(d2);
        JsonNode scoreBefore = score();
        JsonNode commentaryBefore = commentary();

        JsonNode retry = push(d2);

        assertThat(retry.get("result").asText()).isEqualTo("duplicate");
        assertThat(score()).isEqualTo(scoreBefore);          // including receivedAt: the row was not rewritten
        assertThat(commentary()).isEqualTo(commentaryBefore);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM provider_commentary WHERE ball_id = 'b2'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM push_delivery", Integer.class)).isEqualTo(2);
    }

    @Test
    @DisplayName("duplicate deliveryId with a different body is still a duplicate (deliveryId identifies the message)")
    void duplicateDeliveryIdWithDifferentBody() {
        push(event("d1", snap(1, 1, 4, 0, "0.4"), null));
        JsonNode retry = push(event("d1", snap(9, 1, 99, 9, "9.9"), null));
        assertThat(retry.get("result").asText()).isEqualTo("duplicate");
        assertThat(scoreSummary(score())).isEqualTo("4/0 (0.4)");
    }

    @Test
    @DisplayName("older snapshot after a newer one: score keeps the newer tuple, the late ball is still stored in sequence order")
    void olderSnapshotArrivesLate() {
        push(event("d1", snap(1, 1, 4, 0, "0.4"), ball("b1", 1, 1, "four")));
        push(event("d2", snap(2, 1, 4, 1, "0.5"), ball("b2", 2, 1, "out")));
        push(event("d4", snap(4, 1, 10, 1, "1.1"), ball("b4", 4, 1, "six")));
        assertThat(commentarySummary(commentary())).isEqualTo("b1:four|b2:out|b4:six"); // gap at 3 is allowed

        JsonNode late = push(event("d3", snap(3, 1, 8, 1, "1.0"), ball("b3", 3, 1, "edged four")));

        assertThat(late.get("snapshot").asText()).isEqualTo("ignored_not_newer");
        assertThat(late.get("commentary").asText()).isEqualTo("applied");
        assertThat(scoreSummary(score())).isEqualTo("10/1 (1.1)");
        assertThat(commentarySummary(commentary())).isEqualTo("b1:four|b2:out|b3:edged four|b4:six");
    }

    @Test
    @DisplayName("commentary correction: higher revision replaces text, equal or lower revision does not")
    void commentaryCorrection() {
        push(event("d1", null, ball("b1", 1, 1, "four")));
        push(event("d2", null, ball("b2", 2, 1, "out")));

        JsonNode correction = push(event("d5", null, ball("b2", 2, 2, "out, review stays out")));
        assertThat(correction.get("commentary").asText()).isEqualTo("applied");

        JsonNode sameRevision = push(event("d6", null, ball("b2", 2, 2, "something else")));
        JsonNode lowerRevision = push(event("d7", null, ball("b2", 2, 1, "out")));
        assertThat(sameRevision.get("commentary").asText()).isEqualTo("ignored_not_newer");
        assertThat(lowerRevision.get("commentary").asText()).isEqualTo("ignored_not_newer");

        JsonNode items = commentary().get("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(1).get("ballId").asText()).isEqualTo("b2");
        assertThat(items.get(1).get("revision").asInt()).isEqualTo(2);
        assertThat(items.get(1).get("text").asText()).isEqualTo("out, review stays out");
    }

    @Test
    @DisplayName("snapshot tuple rule: (4,1) repeated is ignored, (4,2) correction is applied, (5,1) beats (4,9)")
    void snapshotTupleRule() {
        push(event("d1", snap(4, 1, 10, 1, "1.1"), null));
        assertThat(push(event("d2", snap(4, 1, 99, 9, "9.9"), null)).get("snapshot").asText()).isEqualTo("ignored_not_newer");
        assertThat(scoreSummary(score())).isEqualTo("10/1 (1.1)");

        assertThat(push(event("d3", snap(4, 2, 11, 1, "1.1"), null)).get("snapshot").asText()).isEqualTo("applied");
        assertThat(scoreSummary(score())).isEqualTo("11/1 (1.1)");

        push(event("d4", snap(4, 9, 12, 1, "1.1"), null));
        push(event("d5", snap(5, 1, 13, 1, "1.2"), null));
        assertThat(push(event("d6", snap(4, 10, 0, 0, "0.0"), null)).get("snapshot").asText()).isEqualTo("ignored_not_newer");
        JsonNode score = score();
        assertThat(scoreSummary(score)).isEqualTo("13/1 (1.2)");
        assertThat(score.at("/source/sequence").asLong()).isEqualTo(5);
        assertThat(score.at("/source/revision").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("the assignment's worked push example, step by step")
    void workedExample() {
        Map<String, Object> d2 = event("d2", snap(2, 1, 4, 1, "0.5"), ball("b2", 2, 1, "out"));

        push(event("d1", snap(1, 1, 4, 0, "0.4"), ball("b1", 1, 1, "four")));
        assertState("4/0 (0.4)", "b1:four");
        push(d2);
        assertState("4/1 (0.5)", "b1:four|b2:out");
        push(d2);
        assertState("4/1 (0.5)", "b1:four|b2:out");
        push(event("d4", snap(4, 1, 10, 1, "1.1"), ball("b4", 4, 1, "b4")));
        assertState("10/1 (1.1)", "b1:four|b2:out|b4:b4");
        push(event("d3", snap(3, 1, 8, 1, "1.0"), ball("b3", 3, 1, "b3")));
        assertState("10/1 (1.1)", "b1:four|b2:out|b3:b3|b4:b4");
        push(event("d5", snap(4, 1, 10, 1, "1.1"), ball("b2", 2, 2, "out, review stays out")));
        assertState("10/1 (1.1)", "b1:four|b2:out, review stays out|b3:b3|b4:b4");
    }

    @Test
    @DisplayName("status-only snapshot and commentary-only events are accepted")
    void partialEvents() {
        push(event("d1", snap(1, 1, 4, 0, "0.4"), ball("b1", 1, 1, "four")));
        JsonNode statusOnly = push(event("d2", snap(2, 1, "innings_break", 4, 0, "0.4"), null));
        assertThat(statusOnly.get("commentary").asText()).isEqualTo("absent");
        assertThat(score().get("status").asText()).isEqualTo("innings_break");
        assertThat(get("/matches/" + MATCH).get("status").asText()).isEqualTo("innings_break");
    }

    @Test
    @DisplayName("invalid webhooks are rejected with 4xx and record nothing")
    void invalidWebhooks() {
        ResponseEntity<String> empty = pushRaw(event("d1", null, null));
        assertThat(empty.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        Map<String, Object> badStatus = event("d2", snap(1, 1, "paused", 4, 0, "0.4"), null);
        assertThat(pushRaw(badStatus).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        Map<String, Object> badRevision = event("d3", snap(1, 0, 4, 0, "0.4"), null);
        assertThat(pushRaw(badRevision).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        Map<String, Object> unknownMatch = event("d4", snap(1, 1, 4, 0, "0.4"), null);
        unknownMatch.put("providerMatchId", "a-match-9999");
        assertThat(pushRaw(unknownMatch).getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);

        Map<String, Object> wrongProvider = event("d5", snap(1, 1, 4, 0, "0.4"), null);
        wrongProvider.put("provider", "provider-b");
        assertThat(pushRaw(wrongProvider).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        assertThat(pushRaw("{not json").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM push_delivery", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM provider_snapshot", Integer.class)).isZero();
    }

    private void assertState(String expectedScore, String expectedCommentary) {
        assertThat(scoreSummary(score())).isEqualTo(expectedScore);
        assertThat(commentarySummary(commentary())).isEqualTo(expectedCommentary);
    }
}
