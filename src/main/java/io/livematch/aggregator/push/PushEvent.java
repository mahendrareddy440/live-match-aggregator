package io.livematch.aggregator.push;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.livematch.aggregator.domain.CommentaryPayload;
import io.livematch.aggregator.domain.SnapshotPayload;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;

import java.time.Instant;

/** Provider A webhook body. Either part may be absent, but not both. */
public record PushEvent(
        @NotBlank String provider,
        @NotBlank String deliveryId,
        Instant occurredAt,
        @NotBlank String providerMatchId,
        @Valid SnapshotPayload snapshot,
        @Valid CommentaryPayload commentary) {

    @JsonIgnore
    @AssertTrue(message = "event must carry a snapshot, commentary, or both")
    public boolean isNotEmpty() {
        return snapshot != null || commentary != null;
    }
}
