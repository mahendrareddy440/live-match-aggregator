package io.livematch.aggregator.domain;

import java.util.Set;

public final class Providers {
    public static final String PROVIDER_A = "provider-a";
    public static final String PROVIDER_B = "provider-b";
    public static final Set<String> KNOWN = Set.of(PROVIDER_A, PROVIDER_B);

    private Providers() {
    }
}
