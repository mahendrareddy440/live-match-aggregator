package io.livematch.mock.providerb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Mock polling provider. Every response comes from {@link ProviderBScript}; nothing is random. */
@RestController
public class ProviderBMockController {

    private static final Logger log = LoggerFactory.getLogger(ProviderBMockController.class);
    private static final String PROVIDER = "provider-b";

    private final ProviderBScript script;
    private final ObjectMapper mapper;

    public ProviderBMockController(ProviderBScript script, ObjectMapper mapper) {
        this.script = script;
        this.mapper = mapper;
    }

    @GetMapping("/provider/matches/{id}/score")
    public ResponseEntity<JsonNode> score(@PathVariable String id) {
        return serve(id, "score", "snapshot");
    }

    @GetMapping("/provider/matches/{id}/commentary")
    public ResponseEntity<JsonNode> commentary(@PathVariable String id) {
        return serve(id, "commentary", "items");
    }

    /** Rewinds every script to its first frame. */
    @PostMapping("/provider/admin/reset")
    public Map<String, String> reset() {
        script.reset();
        return Map.of("result", "reset");
    }

    @GetMapping("/provider/admin/state")
    public Map<String, Integer> state() {
        return script.cursors();
    }

    private ResponseEntity<JsonNode> serve(String providerMatchId, String endpoint, String field) {
        if (!script.knows(providerMatchId)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(error("unknown match " + providerMatchId));
        }
        return script.next(providerMatchId, endpoint).map(frame -> {
            log.info("provider-b {} {} frame {}/{}: {}", providerMatchId, endpoint, frame.index() + 1, frame.total(), frame.note());
            if (frame.isError()) {
                int status = frame.body().get("error").asInt(503);
                return ResponseEntity.status(status).body((JsonNode) error("temporarily unavailable"));
            }
            ObjectNode body = mapper.createObjectNode();
            body.put("provider", PROVIDER);
            body.put("providerMatchId", providerMatchId);
            body.set(field, frame.body().get(field));
            return ResponseEntity.ok((JsonNode) body);
        }).orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(error("no " + endpoint + " script")));
    }

    private ObjectNode error(String message) {
        ObjectNode node = mapper.createObjectNode();
        node.put("error", message);
        return node;
    }
}
