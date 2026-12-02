package io.livematch.aggregator.api;

import io.livematch.aggregator.domain.MatchStatus;
import io.livematch.aggregator.service.MatchQueryService.CommentaryView;
import io.livematch.aggregator.service.MatchQueryService.MatchView;
import io.livematch.aggregator.service.MatchQueryService.ProviderStateView;
import io.livematch.aggregator.store.StoreModels.PollStatusRow;
import io.livematch.aggregator.store.StoreModels.StoredCommentary;
import io.livematch.aggregator.store.StoreModels.StoredSnapshot;

import java.time.Instant;
import java.util.List;

/** Client-facing JSON shapes. Kept separate from storage rows so the API can evolve on its own. */
public final class ApiModels {
    private ApiModels() {
    }

    /**
     * Status is "scheduled" until a provider has sent a snapshot (an assumption, documented in DESIGN.md).
     * score is null until then.
     */
    public record MatchSummary(String matchId, String name, MatchStatus status, Score score) {
        static MatchSummary of(MatchView v) {
            return new MatchSummary(v.match().matchId(), v.match().name(), statusOf(v), v.score().map(Score::of).orElse(null));
        }
    }

    public record MatchDetail(String matchId, String name, MatchStatus status, Score score, List<ProviderRef> providers) {
        static MatchDetail of(MatchView v) {
            return new MatchDetail(v.match().matchId(), v.match().name(), statusOf(v),
                    v.score().map(Score::of).orElse(null),
                    v.providers().stream().map(l -> new ProviderRef(l.provider(), l.providerMatchId(), l.priority())).toList());
        }
    }

    public record ProviderRef(String provider, String providerMatchId, int priority) {
    }

    public record Score(int innings, int runs, int wickets, String overs, Source source) {
        static Score of(StoredSnapshot s) {
            return new Score(s.innings(), s.runs(), s.wickets(), s.overs(),
                    new Source(s.provider(), s.sequence(), s.revision(), s.sourceTime(), s.receivedAt()));
        }
    }

    /** Which provider tuple the client is looking at, and how fresh it is. */
    public record Source(String provider, long sequence, int revision, Instant providerTime, Instant receivedAt) {
    }

    public record ScoreResponse(String matchId, MatchStatus status, Integer innings, Integer runs, Integer wickets,
                                String overs, Source source) {
        static ScoreResponse of(MatchView v) {
            return v.score().map(s -> new ScoreResponse(v.match().matchId(), s.status(), s.innings(), s.runs(),
                            s.wickets(), s.overs(),
                            new Source(s.provider(), s.sequence(), s.revision(), s.sourceTime(), s.receivedAt())))
                    .orElse(new ScoreResponse(v.match().matchId(), MatchStatus.SCHEDULED, null, null, null, null, null));
        }
    }

    public record CommentaryResponse(String matchId, String source, List<Ball> items) {
        static CommentaryResponse of(CommentaryView v) {
            return new CommentaryResponse(v.matchId(), v.source(), v.items().stream().map(Ball::of).toList());
        }
    }

    public record Ball(String ballId, long sequence, int revision, int innings, int over, int ball, String text,
                       Instant occurredAt) {
        static Ball of(StoredCommentary c) {
            return new Ball(c.ballId(), c.sequence(), c.revision(), c.innings(), c.over(), c.ball(), c.text(), c.occurredAt());
        }
    }

    public record ProviderState(String provider, String providerMatchId, int priority, Snapshot snapshot,
                                int commentaryItems, List<PollHealth> poll) {
        static ProviderState of(ProviderStateView v) {
            return new ProviderState(v.link().provider(), v.link().providerMatchId(), v.link().priority(),
                    v.snapshot().map(Snapshot::of).orElse(null), v.commentaryItems(),
                    v.pollStatus().stream().map(PollHealth::of).toList());
        }
    }

    public record Snapshot(long sequence, int revision, MatchStatus status, int innings, int runs, int wickets,
                           String overs, Instant providerTime, Instant receivedAt) {
        static Snapshot of(StoredSnapshot s) {
            return new Snapshot(s.sequence(), s.revision(), s.status(), s.innings(), s.runs(), s.wickets(), s.overs(),
                    s.sourceTime(), s.receivedAt());
        }
    }

    public record PollHealth(String endpoint, Instant lastSuccessAt, Instant lastErrorAt, String lastError,
                             int consecutiveFailures) {
        static PollHealth of(PollStatusRow r) {
            return new PollHealth(r.endpoint(), r.lastSuccessAt(), r.lastErrorAt(), r.lastError(), r.consecutiveFailures());
        }
    }

    public record ErrorResponse(String error, String message) {
    }

    private static MatchStatus statusOf(MatchView v) {
        return v.score().map(StoredSnapshot::status).orElse(MatchStatus.SCHEDULED);
    }
}
