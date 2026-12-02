package io.livematch;

import io.livematch.aggregator.AggregatorConfig;
import io.livematch.mock.providera.ProviderAConfig;
import io.livematch.mock.providerb.ProviderBConfig;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Import;

/**
 * One jar, three roles, selected by Spring profile:
 * <ul>
 *   <li>{@code aggregator} (default) - the aggregation service and client read API</li>
 *   <li>{@code provider-a} - the mock push provider: replays a scripted webhook timeline, then exits</li>
 *   <li>{@code provider-b} - the mock polling provider: HTTP endpoints with a scripted, evolving match</li>
 * </ul>
 * Each role's beans live in their own package and are only scanned when that profile is active.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@Import({AggregatorConfig.class, ProviderAConfig.class, ProviderBConfig.class})
public class LiveMatchApplication {

    public static void main(String[] args) {
        SpringApplication.run(LiveMatchApplication.class, args);
    }
}
