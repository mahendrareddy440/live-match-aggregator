package io.livematch.aggregator.store;

import io.livematch.aggregator.domain.MatchStatus;

import java.time.Instant;

/** Rows read back from the database. */
public final class StoreModels {
    private StoreModels() {
    }

    public record MatchRow(String matchId, String name) {
    }

    /** One provider feeding a match; lower priority number wins. */
    public record ProviderLink(String matchId, String provider, String providerMatchId, int priority) {
    }

    public record StoredSnapshot(String matchId, String provider, long sequence, int revision, MatchStatus status,
                                 int innings, int runs, int wickets, String overs,
                                 Instant sourceTime, Instant receivedAt) {
    }

    public record StoredCommentary(String provider, String ballId, long sequence, int revision, int innings,
                                   int over, int ball, String text, Instant occurredAt, Instant receivedAt) {
    }

    public record PollStatusRow(String provider, String endpoint, Instant lastSuccessAt, Instant lastErrorAt,
                                String lastError, int consecutiveFailures) {
    }
}
