package io.livematch;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Concurrent webhooks for the same match must give the same result as any serial order would. */
class ConcurrencyTest extends IntegrationTestBase {

    @Test
    @DisplayName("concurrent snapshots in shuffled order: the greatest (sequence, revision) wins")
    void concurrentSnapshots() throws Exception {
        List<Map<String, Object>> events = new ArrayList<>();
        int id = 0;
        for (int seq = 1; seq <= 30; seq++) {
            events.add(event("s" + (id++), snap(seq, 1, seq, 0, seq + ".0"), null));
        }
        events.add(event("s" + (id++), snap(30, 3, 303, 3, "30.3"), null));
        events.add(event("s" + (id++), snap(30, 2, 302, 2, "30.2"), null));
        Collections.shuffle(events, new Random(42));

        List<JsonNode> responses = runConcurrently(events.stream().<Callable<JsonNode>>map(e -> () -> push(e)).toList());

        assertThat(responses).allMatch(r -> r.get("result").asText().equals("accepted"));
        assertThat(responses.stream().filter(r -> r.get("snapshot").asText().equals("applied")).count()).isGreaterThanOrEqualTo(1);
        JsonNode score = score();
        assertThat(score.at("/source/sequence").asLong()).isEqualTo(30);
        assertThat(score.at("/source/revision").asInt()).isEqualTo(3);
        assertThat(scoreSummary(score)).isEqualTo("303/3 (30.3)");
    }

    @Test
    @DisplayName("the same deliveryId posted concurrently is processed exactly once")
    void concurrentDuplicates() throws Exception {
        Map<String, Object> event = event("dup-1", snap(1, 1, 4, 0, "0.4"), ball("b1", 1, 1, "four"));
        List<Callable<JsonNode>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            calls.add(() -> push(event));
        }

        List<JsonNode> responses = runConcurrently(calls);

        assertThat(responses.stream().filter(r -> r.get("result").asText().equals("accepted")).count()).isEqualTo(1);
        assertThat(responses.stream().filter(r -> r.get("result").asText().equals("duplicate")).count()).isEqualTo(19);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM provider_commentary", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("concurrent corrections of one ball: the highest revision's text is stored")
    void concurrentCorrections() throws Exception {
        List<Callable<JsonNode>> calls = new ArrayList<>();
        for (int rev = 1; rev <= 20; rev++) {
            Map<String, Object> e = event("c" + rev, null, ball("b1", 1, rev, "text r" + rev));
            calls.add(() -> push(e));
        }
        Collections.shuffle(calls, new Random(7));

        runConcurrently(calls);

        JsonNode items = commentary().get("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0).get("revision").asInt()).isEqualTo(20);
        assertThat(items.get(0).get("text").asText()).isEqualTo("text r20");
    }

    private static List<JsonNode> runConcurrently(List<Callable<JsonNode>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<JsonNode>> futures = new ArrayList<>();
            for (Callable<JsonNode> call : calls) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            List<JsonNode> results = new ArrayList<>();
            for (Future<JsonNode> f : futures) {
                results.add(f.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
