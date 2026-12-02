package io.livematch.mock.providerb;

import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("provider-b")
@ComponentScan
public class ProviderBConfig {
}
