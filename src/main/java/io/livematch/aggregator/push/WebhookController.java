package io.livematch.aggregator.push;

import io.livematch.aggregator.domain.ApplyResult;
import io.livematch.aggregator.domain.Providers;
import io.livematch.aggregator.service.IngestionService;
import io.livematch.aggregator.service.IngestionService.PushOutcome;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Webhook for Provider A.
 *
 * <p>Response contract:
 * <ul>
 *   <li>{@code 200 accepted}: the event and its effects are committed. {@code snapshot}/{@code commentary} say
 *       whether each part was applied or ignored as not newer. Do not retry.</li>
 *   <li>{@code 200 duplicate}: this deliveryId was already committed earlier. Do not retry.</li>
 *   <li>{@code 400}: malformed event. Retrying the same body will fail again.</li>
 *   <li>{@code 422}: providerMatchId is not mapped to a match. Retrying will fail until it is configured.</li>
 *   <li>{@code 5xx}, timeout, or connection reset: the outcome is unknown. Retry with the SAME deliveryId;
 *       if the first attempt did commit, the retry is answered {@code duplicate}.</li>
 * </ul>
 */
@RestController
public class WebhookController {

    private final IngestionService ingestion;

    public WebhookController(IngestionService ingestion) {
        this.ingestion = ingestion;
    }

    public record WebhookResponse(String result, String deliveryId, String matchId, ApplyResult snapshot,
                                  ApplyResult commentary) {
    }

    @PostMapping("/webhooks/provider-a")
    public ResponseEntity<WebhookResponse> providerA(@Valid @RequestBody PushEvent event) {
        if (!Providers.PROVIDER_A.equals(event.provider())) {
            throw new IllegalArgumentException("this webhook only accepts provider '" + Providers.PROVIDER_A
                    + "', got '" + event.provider() + "'");
        }
        PushOutcome outcome = ingestion.ingestPush(Providers.PROVIDER_A, event);
        if (outcome.duplicate()) {
            return ResponseEntity.ok(new WebhookResponse("duplicate", event.deliveryId(), outcome.matchId(), null, null));
        }
        return ResponseEntity.ok(new WebhookResponse("accepted", event.deliveryId(), outcome.matchId(),
                outcome.snapshot(), outcome.commentary()));
    }
}
