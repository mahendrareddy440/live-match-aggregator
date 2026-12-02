package io.livematch.mock.providerb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Deterministic, call-count driven timeline. The N-th request to an endpoint for a match gets frame N of that
 * endpoint's script; after the last frame, the last frame repeats (an unchanged response). Score and commentary
 * have independent cursors.
 *
 * <p>Script format: {@code { "matches": { "<providerMatchId>": { "score": [frame...], "commentary": [frame...] } } }}
 * where a frame is {@code {"note": "...", "snapshot": {...}}}, {@code {"note": "...", "items": [...]}} or
 * {@code {"note": "...", "error": 503}}.
 */
@Component
public class ProviderBScript {

    public record Frame(int index, int total, JsonNode body) {
        public boolean isError() {
            return body.has("error");
        }

        public String note() {
            return body.path("note").asText("");
        }
    }

    private final JsonNode script;
    private final Map<String, AtomicInteger> cursors = new ConcurrentHashMap<>();

    public ProviderBScript(ObjectMapper mapper, @Value("${provider-b.scenario:default}") String scenario) throws IOException {
        this.script = load(mapper, scenario);
    }

    public boolean knows(String providerMatchId) {
        return script.path("matches").has(providerMatchId);
    }

    /** Returns the next frame for this endpoint and advances its cursor. */
    public Optional<Frame> next(String providerMatchId, String endpoint) {
        JsonNode frames = script.path("matches").path(providerMatchId).path(endpoint);
        if (!frames.isArray() || frames.isEmpty()) {
            return Optional.empty();
        }
        int call = cursors.computeIfAbsent(providerMatchId + "/" + endpoint, k -> new AtomicInteger()).getAndIncrement();
        int index = Math.min(call, frames.size() - 1);
        return Optional.of(new Frame(index, frames.size(), frames.get(index)));
    }

    public void reset() {
        cursors.clear();
    }

    public Map<String, Integer> cursors() {
        Map<String, Integer> out = new LinkedHashMap<>();
        cursors.forEach((k, v) -> out.put(k, v.get()));
        return out;
    }

    private static JsonNode load(ObjectMapper mapper, String nameOrPath) throws IOException {
        if (nameOrPath.endsWith(".json")) {
            return mapper.readTree(Files.readString(Path.of(nameOrPath)));
        }
        String resource = "scenarios/provider-b/" + nameOrPath + ".json";
        try (InputStream in = ProviderBScript.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("scenario not found: " + resource);
            }
            return mapper.readTree(in);
        }
    }
}
