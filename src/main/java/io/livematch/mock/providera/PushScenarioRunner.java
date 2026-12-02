package io.livematch.mock.providera;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Replays a scripted webhook timeline, in file order, with no randomness.
 *
 * <p>Scenario file format:
 * <pre>{ "name": "...", "steps": [ {"note": "...", "event": {...webhook body...}},
 *                                 {"note": "...", "resend": "d2"} ] }</pre>
 * {@code resend} re-posts the byte-identical body of an earlier deliveryId (a provider retry).
 *
 * <p>Delivery behaves like a real provider: a 2xx is final, a 4xx is logged and not retried, and a 5xx or a
 * connection error is retried with the same body (same deliveryId) and exponential backoff.
 */
public class PushScenarioRunner {

    private static final Logger log = LoggerFactory.getLogger(PushScenarioRunner.class);

    public record StepResult(String note, String deliveryId, int httpStatus, String responseBody, int attempts) {
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final ObjectMapper mapper;
    private final int maxAttempts;
    private final long stepDelayMs;

    public PushScenarioRunner(ObjectMapper mapper, int maxAttempts, long stepDelayMs) {
        this.mapper = mapper;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.stepDelayMs = stepDelayMs;
    }

    /** Loads {@code name} from classpath:scenarios/provider-a/, or from a file when it ends in .json. */
    public JsonNode load(String nameOrPath) throws IOException {
        if (nameOrPath.endsWith(".json")) {
            return mapper.readTree(Files.readString(Path.of(nameOrPath)));
        }
        String resource = "scenarios/provider-a/" + nameOrPath + ".json";
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("scenario not found: " + resource);
            }
            return mapper.readTree(in);
        }
    }

    public List<StepResult> run(JsonNode scenario, String webhookUrl) throws InterruptedException {
        Map<String, String> sentBodies = new HashMap<>();
        List<StepResult> results = new ArrayList<>();
        log.info("provider-a: running scenario '{}' against {}", scenario.path("name").asText(), webhookUrl);
        for (JsonNode step : scenario.withArray("steps")) {
            String note = step.path("note").asText("");
            String deliveryId;
            String body;
            if (step.has("resend")) {
                deliveryId = step.get("resend").asText();
                body = sentBodies.get(deliveryId);
                if (body == null) {
                    throw new IllegalStateException("resend of unknown deliveryId " + deliveryId);
                }
            } else {
                JsonNode event = step.get("event");
                deliveryId = event.path("deliveryId").asText();
                body = event.toString();
                sentBodies.put(deliveryId, body);
            }
            StepResult result = deliver(note, deliveryId, body, webhookUrl);
            log.info("provider-a: {} [{}] -> {} {}", note, deliveryId, result.httpStatus(), result.responseBody());
            results.add(result);
            if (stepDelayMs > 0) {
                Thread.sleep(stepDelayMs);
            }
        }
        return results;
    }

    private StepResult deliver(String note, String deliveryId, String body, String url) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        long backoffMs = 200;
        String lastError = "";
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() < 500) {
                    return new StepResult(note, deliveryId, response.statusCode(), response.body(), attempt);
                }
                lastError = "HTTP " + response.statusCode();
            } catch (IOException e) {
                lastError = e.toString();
            }
            log.warn("provider-a: delivery {} attempt {} failed ({}), retrying with same deliveryId",
                    deliveryId, attempt, lastError);
            Thread.sleep(backoffMs);
            backoffMs = Math.min(backoffMs * 2, 2000);
        }
        return new StepResult(note, deliveryId, -1, "gave up: " + lastError, maxAttempts);
    }
}
