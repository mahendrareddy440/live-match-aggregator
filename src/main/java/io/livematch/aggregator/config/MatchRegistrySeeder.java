package io.livematch.aggregator.config;

import io.livematch.aggregator.config.AggregatorProperties.MatchConfig;
import io.livematch.aggregator.config.AggregatorProperties.ProviderMapping;
import io.livematch.aggregator.domain.Providers;
import io.livematch.aggregator.store.MatchStore;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Writes the configured matches and provider-id mappings to the database at startup, before the web server
 * accepts webhooks or the poller runs. (Spring Boot initialises JDBC beans after Flyway has migrated.)
 */
@Component
public class MatchRegistrySeeder {

    private static final Logger log = LoggerFactory.getLogger(MatchRegistrySeeder.class);

    private final AggregatorProperties properties;
    private final MatchStore store;

    public MatchRegistrySeeder(AggregatorProperties properties, MatchStore store) {
        this.properties = properties;
        this.store = store;
    }

    /** Every statement is an idempotent upsert, so re-running on restart is safe. */
    @PostConstruct
    public void seed() {
        for (MatchConfig match : properties.matches()) {
            store.upsertMatch(match.id(), match.name());
            int priority = 0;
            for (ProviderMapping mapping : match.providers()) {
                if (!Providers.KNOWN.contains(mapping.provider())) {
                    throw new IllegalStateException("unknown provider in configuration: " + mapping.provider());
                }
                store.upsertProviderLink(match.id(), mapping.provider(), mapping.providerMatchId(), priority++);
            }
            log.info("Registered match {} with providers {}", match.id(), match.providers());
        }
    }
}
