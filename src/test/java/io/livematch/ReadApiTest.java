package io.livematch;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

class ReadApiTest extends IntegrationTestBase {

    @Test
    @DisplayName("a known match with no data yet: scheduled, no score, empty commentary")
    void emptyMatch() {
        JsonNode matches = get("/matches");
        assertThat(matches).hasSize(1);
        assertThat(matches.get(0).get("matchId").asText()).isEqualTo(MATCH);
        assertThat(matches.get(0).get("status").asText()).isEqualTo("scheduled");
        assertThat(matches.get(0).get("score").isNull()).isTrue();

        JsonNode score = score();
        assertThat(score.get("status").asText()).isEqualTo("scheduled");
        assertThat(score.get("runs").isNull()).isTrue();

        JsonNode commentary = commentary();
        assertThat(commentary.get("items")).isEmpty();
        assertThat(commentary.get("source").isNull()).isTrue();
    }

    @Test
    @DisplayName("an unknown match id is a 404 on every route")
    void unknownMatch() {
        for (String path : new String[]{"/matches/nope", "/matches/nope/score", "/matches/nope/commentary", "/matches/nope/providers"}) {
            assertThat(rest.getForEntity(path, String.class).getStatusCode()).as(path).isEqualTo(HttpStatus.NOT_FOUND);
        }
    }

    @Test
    @DisplayName("list and detail show status and a summary score once one exists")
    void listAndDetail() {
        push(event("d1", snap(1, 1, 4, 0, "0.4"), ball("b1", 1, 1, "four")));

        JsonNode summary = get("/matches").get(0);
        assertThat(summary.get("status").asText()).isEqualTo("live");
        assertThat(summary.at("/score/runs").asInt()).isEqualTo(4);
        assertThat(summary.at("/score/source/provider").asText()).isEqualTo("provider-a");

        JsonNode detail = get("/matches/" + MATCH);
        assertThat(detail.get("providers")).hasSize(2);
        assertThat(detail.at("/providers/0/provider").asText()).isEqualTo("provider-a");
        assertThat(detail.at("/score/overs").asText()).isEqualTo("0.4");
    }

    @Test
    @DisplayName("an unknown ?provider= is a 400")
    void unknownProviderParam() {
        assertThat(rest.getForEntity("/matches/" + MATCH + "/score?provider=provider-z", String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
