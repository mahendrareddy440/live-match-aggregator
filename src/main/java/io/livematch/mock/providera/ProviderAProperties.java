package io.livematch.mock.providera;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "provider-a")
public record ProviderAProperties(String webhookUrl, String scenario, long stepDelayMs, int maxAttempts,
                                  boolean exitOnFinish) {
}
