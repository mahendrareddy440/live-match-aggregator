package io.livematch.aggregator.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.livematch.aggregator.domain.ApplyResult;
import io.livematch.aggregator.domain.CommentaryPayload;
import io.livematch.aggregator.domain.SnapshotPayload;
import io.livematch.aggregator.push.PushEvent;
import io.livematch.aggregator.store.MatchStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * The single place where provider data enters the store. Push and poll both end up here, so they share exactly
 * the same snapshot / revision rules; the paths only differ in how a message is identified as a duplicate.
 */
@Service
public class IngestionService {

    private static final Logger log = LoggerFactory.getLogger(IngestionService.class);

    private final MatchStore store;
    private final ObjectMapper objectMapper;

    public IngestionService(MatchStore store, ObjectMapper objectMapper) {
        this.store = store;
        this.objectMapper = objectMapper;
    }

    public record PushOutcome(boolean duplicate, String matchId, ApplyResult snapshot, ApplyResult commentary) {
    }

    public record PollOutcome(int applied, int ignored) {
    }

    /**
     * Applies one webhook event atomically: the delivery record and the state it changes commit together.
     * If the process dies before commit, nothing is stored and a retry is processed normally; once committed,
     * a retry with the same deliveryId is recognised as a duplicate and changes nothing.
     */
    @Transactional
    public PushOutcome ingestPush(String provider, PushEvent event) {
        String matchId = store.resolveMatchId(provider, event.providerMatchId())
                .orElseThrow(() -> new UnknownProviderMatchException(provider, event.providerMatchId()));

        if (!store.claimDelivery(provider, event.deliveryId(), matchId, event.occurredAt(), toJson(event))) {
            log.info("push {} {}: duplicate delivery, ignored", provider, event.deliveryId());
            return new PushOutcome(true, matchId, ApplyResult.ABSENT, ApplyResult.ABSENT);
        }

        ApplyResult snapshot = ApplyResult.ABSENT;
        if (event.snapshot() != null) {
            snapshot = applySnapshot(matchId, provider, event.snapshot(), event.occurredAt());
        }
        ApplyResult commentary = ApplyResult.ABSENT;
        if (event.commentary() != null) {
            commentary = applyCommentary(matchId, provider, event.commentary(), event.occurredAt());
        }
        log.info("push {} {}: snapshot={} commentary={}", provider, event.deliveryId(), snapshot, commentary);
        return new PushOutcome(false, matchId, snapshot, commentary);
    }

    /** Applies one polled score response. A stale or repeated poll is simply not strictly newer. */
    @Transactional
    public ApplyResult ingestPolledSnapshot(String matchId, String provider, SnapshotPayload snapshot) {
        return applySnapshot(matchId, provider, snapshot, snapshot.asOf());
    }

    /** Applies a polled commentary list. Each ball is upserted by ballId, so an unchanged list adds nothing. */
    @Transactional
    public PollOutcome ingestPolledCommentary(String matchId, String provider, List<CommentaryPayload> items) {
        int applied = 0;
        int ignored = 0;
        for (CommentaryPayload item : sortedBySequence(items)) {
            if (applyCommentary(matchId, provider, item, item.occurredAt()) == ApplyResult.APPLIED) {
                applied++;
            } else {
                ignored++;
            }
        }
        return new PollOutcome(applied, ignored);
    }

    private ApplyResult applySnapshot(String matchId, String provider, SnapshotPayload s, Instant sourceTime) {
        return store.applySnapshot(matchId, provider, s, sourceTime) ? ApplyResult.APPLIED : ApplyResult.IGNORED_NOT_NEWER;
    }

    private ApplyResult applyCommentary(String matchId, String provider, CommentaryPayload c, Instant occurredAt) {
        return store.applyCommentary(matchId, provider, c, occurredAt) ? ApplyResult.APPLIED : ApplyResult.IGNORED_NOT_NEWER;
    }

    /** Same ballId twice in one response: apply in sequence order; the revision rule decides the winner. */
    private static List<CommentaryPayload> sortedBySequence(List<CommentaryPayload> items) {
        List<CommentaryPayload> copy = new ArrayList<>(items);
        copy.sort((a, b) -> Long.compare(a.sequence(), b.sequence()));
        return copy;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialise payload", e);
        }
    }
}
