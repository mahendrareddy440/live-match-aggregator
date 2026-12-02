package io.livematch.aggregator.service;

public class UnknownProviderMatchException extends RuntimeException {
    public UnknownProviderMatchException(String provider, String providerMatchId) {
        super("no client match is mapped to " + provider + " match '" + providerMatchId + "'");
    }
}
