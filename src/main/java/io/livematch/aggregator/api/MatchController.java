package io.livematch.aggregator.api;

import io.livematch.aggregator.api.ApiModels.CommentaryResponse;
import io.livematch.aggregator.api.ApiModels.MatchDetail;
import io.livematch.aggregator.api.ApiModels.MatchSummary;
import io.livematch.aggregator.api.ApiModels.ProviderState;
import io.livematch.aggregator.api.ApiModels.ScoreResponse;
import io.livematch.aggregator.service.MatchQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class MatchController {

    private final MatchQueryService query;

    public MatchController(MatchQueryService query) {
        this.query = query;
    }

    @GetMapping("/matches")
    public List<MatchSummary> matches() {
        return query.listMatches().stream().map(MatchSummary::of).toList();
    }

    @GetMapping("/matches/{id}")
    public MatchDetail match(@PathVariable String id) {
        return MatchDetail.of(query.match(id));
    }

    /** {@code ?provider=} reads one provider's stored score instead of applying the precedence rule. */
    @GetMapping("/matches/{id}/score")
    public ScoreResponse score(@PathVariable String id, @RequestParam(required = false) String provider) {
        return ScoreResponse.of(query.match(id, provider));
    }

    /** {@code ?provider=} reads one provider's commentary instead of applying the precedence rule. */
    @GetMapping("/matches/{id}/commentary")
    public CommentaryResponse commentary(@PathVariable String id, @RequestParam(required = false) String provider) {
        return CommentaryResponse.of(query.commentary(id, provider));
    }

    /** Operational view: what each provider has delivered and whether polling is healthy. */
    @GetMapping("/matches/{id}/providers")
    public List<ProviderState> providers(@PathVariable String id) {
        return query.providerStates(id).stream().map(ProviderState::of).toList();
    }
}
