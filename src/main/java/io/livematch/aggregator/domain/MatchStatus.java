package io.livematch.aggregator.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

public enum MatchStatus {
    SCHEDULED, LIVE, INNINGS_BREAK, COMPLETED, ABANDONED;

    @JsonValue
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    @JsonCreator
    public static MatchStatus fromWire(String value) {
        if (value == null) {
            return null;
        }
        for (MatchStatus s : values()) {
            if (s.wire().equals(value)) {
                return s;
            }
        }
        throw new IllegalArgumentException("unknown match status: " + value);
    }
}
