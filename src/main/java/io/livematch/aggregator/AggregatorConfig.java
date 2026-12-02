package io.livematch.aggregator;

import io.livematch.aggregator.config.AggregatorProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@Profile("aggregator")
@ComponentScan
@EnableScheduling
@EnableConfigurationProperties(AggregatorProperties.class)
public class AggregatorConfig {
}
