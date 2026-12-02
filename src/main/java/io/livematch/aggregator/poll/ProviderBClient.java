package io.livematch.aggregator.poll;

import io.livematch.aggregator.config.AggregatorProperties;
import io.livematch.aggregator.domain.CommentaryPayload;
import io.livematch.aggregator.domain.SnapshotPayload;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;

/** HTTP client for the polling provider. Any non-2xx, timeout or connection error surfaces as an exception. */
@Component
public class ProviderBClient {

    public record ScoreResponse(String provider, String providerMatchId, @NotNull @Valid SnapshotPayload snapshot) {
    }

    public record CommentaryResponse(String provider, String providerMatchId,
                                     @NotNull List<@NotNull @Valid CommentaryPayload> items) {
    }

    private final RestClient http;

    public ProviderBClient(AggregatorProperties properties, RestClient.Builder builder) {
        AggregatorProperties.Poll poll = properties.poll();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(poll.connectTimeoutMs());
        factory.setReadTimeout(poll.readTimeoutMs());
        this.http = builder.baseUrl(poll.providerBBaseUrl()).requestFactory(factory).build();
    }

    public ScoreResponse fetchScore(String providerMatchId) {
        return http.get().uri("/provider/matches/{id}/score", providerMatchId)
                .retrieve().body(ScoreResponse.class);
    }

    public CommentaryResponse fetchCommentary(String providerMatchId) {
        return http.get().uri("/provider/matches/{id}/commentary", providerMatchId)
                .retrieve().body(CommentaryResponse.class);
    }
}
