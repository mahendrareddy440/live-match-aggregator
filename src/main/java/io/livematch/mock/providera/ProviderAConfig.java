package io.livematch.mock.providera;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("provider-a")
@ComponentScan
@EnableConfigurationProperties(ProviderAProperties.class)
public class ProviderAConfig {
}
