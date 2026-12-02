package io.livematch.aggregator.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.List;

/**
 * Match registry and polling configuration.
 *
 * <p>The order of {@code providers} under a match IS the precedence rule: the first provider that has
 * data for a stream (score or commentary) is the one clients see.
 */
@Validated
@ConfigurationProperties(prefix = "aggregator")
public record AggregatorProperties(@Valid @NotEmpty List<MatchConfig> matches, @Valid Poll poll) {

    public record MatchConfig(@NotBlank String id, String name, @Valid @NotEmpty List<ProviderMapping> providers) {
    }

    public record ProviderMapping(@NotBlank String provider, @NotBlank String providerMatchId) {
    }

    public record Poll(boolean enabled,
                       long intervalMs,
                       @NotBlank String providerBBaseUrl,
                       int connectTimeoutMs,
                       int readTimeoutMs) {
    }
}
