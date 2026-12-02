package io.livematch.aggregator.domain;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;

/**
 * One commentary item as it arrives on the wire (push or poll).
 * {@code occurredAt} is per item on the polling provider; on push it comes from the event envelope.
 */
public record CommentaryPayload(
        @NotBlank String ballId,
        @NotNull @Min(0) Long sequence,
        @NotNull @Min(1) Integer revision,
        @NotNull @Min(1) Integer innings,
        @NotNull @Min(0) Integer over,
        @NotNull @Min(0) Integer ball,
        @NotNull String text,
        Instant occurredAt) {
}
