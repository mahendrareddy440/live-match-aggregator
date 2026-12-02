package io.livematch;

import io.livematch.aggregator.domain.CommentaryPayload;
import io.livematch.aggregator.domain.MatchStatus;
import io.livematch.aggregator.domain.SnapshotPayload;
import io.livematch.aggregator.service.IngestionService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PrecedenceTest extends IntegrationTestBase {

    @Autowired
    IngestionService ingestion;

    @Test
    @DisplayName("primary provider (A) wins when it has data; B is served only while A has none; sequences never compared across providers")
    void primaryWins() {
        // B has a much larger sequence number; that must not matter.
        ingestion.ingestPolledSnapshot(MATCH, "provider-b",
                new SnapshotPayload(500L, 1, MatchStatus.LIVE, 1, 20, 2, "3.0", null));
        ingestion.ingestPolledCommentary(MATCH, "provider-b",
                List.of(new CommentaryPayload("inn1-3.0", 900L, 1, 1, 3, 0, "from B", null)));

        assertThat(score().at("/source/provider").asText()).isEqualTo("provider-b");
        assertThat(commentary().get("source").asText()).isEqualTo("provider-b");

        push(event("d1", snap(1, 1, 4, 0, "0.4"), ball("b1", 1, 1, "from A")));

        assertThat(score().at("/source/provider").asText()).isEqualTo("provider-a");
        assertThat(scoreSummary(score())).isEqualTo("4/0 (0.4)");
        assertThat(commentary().get("source").asText()).isEqualTo("provider-a");
        assertThat(commentarySummary(commentary())).isEqualTo("b1:from A");

        // Each provider's own state stays inspectable.
        assertThat(scoreSummary(get("/matches/" + MATCH + "/score?provider=provider-b"))).isEqualTo("20/2 (3.0)");
        assertThat(get("/matches/" + MATCH + "/commentary?provider=provider-b").at("/items/0/text").asText()).isEqualTo("from B");
    }
}
