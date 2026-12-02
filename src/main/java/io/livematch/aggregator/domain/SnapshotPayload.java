package io.livematch.aggregator.domain;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;

/**
 * A provider scoreboard snapshot as it arrives on the wire (push or poll).
 * {@code asOf} is only sent by the polling provider; it never decides which snapshot wins.
 */
public record SnapshotPayload(
        @NotNull @Min(0) Long sequence,
        @NotNull @Min(1) Integer revision,
        @NotNull MatchStatus status,
        @NotNull @Min(1) Integer innings,
        @NotNull @Min(0) Integer runs,
        @NotNull @Min(0) Integer wickets,
        @NotNull String overs,
        Instant asOf) {
}
