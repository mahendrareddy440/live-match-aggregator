package io.livematch.aggregator.domain;

import com.fasterxml.jackson.annotation.JsonValue;

/** Outcome of offering one snapshot or commentary item to the store. */
public enum ApplyResult {
    /** Stored: it was strictly newer than what we had (or the first we saw). */
    APPLIED,
    /** Not stored: we already hold an equal or newer (sequence, revision) / revision. */
    IGNORED_NOT_NEWER,
    /** The message did not carry this part. */
    ABSENT;

    @JsonValue
    public String wire() {
        return name().toLowerCase();
    }
}
