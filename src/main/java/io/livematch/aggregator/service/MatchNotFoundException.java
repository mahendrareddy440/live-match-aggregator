package io.livematch.aggregator.service;

public class MatchNotFoundException extends RuntimeException {
    public MatchNotFoundException(String matchId) {
        super("unknown match id: " + matchId);
    }
}
