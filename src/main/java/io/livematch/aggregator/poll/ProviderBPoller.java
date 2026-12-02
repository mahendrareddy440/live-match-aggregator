package io.livematch.aggregator.poll;

import io.livematch.aggregator.config.AggregatorProperties;
import io.livematch.aggregator.domain.ApplyResult;
import io.livematch.aggregator.domain.Providers;
import io.livematch.aggregator.poll.ProviderBClient.CommentaryResponse;
import io.livematch.aggregator.poll.ProviderBClient.ScoreResponse;
import io.livematch.aggregator.service.IngestionService;
import io.livematch.aggregator.service.IngestionService.PollOutcome;
import io.livematch.aggregator.store.MatchStore;
import io.livematch.aggregator.store.StoreModels.ProviderLink;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.stream.Collectors;

/**
 * Polls Provider B for every mapped match. Score and commentary are polled independently: a failure of one
 * endpoint never touches stored state, so clients keep reading the last good data.
 *
 * <p>Runs on a single scheduler thread with fixed delay, so polls for one match never overlap with each other.
 * They can overlap with webhook writes; the store's conditional upserts make that safe.
 */
@Component
public class ProviderBPoller {

    private static final Logger log = LoggerFactory.getLogger(ProviderBPoller.class);
    static final String SCORE = "score";
    static final String COMMENTARY = "commentary";

    private final AggregatorProperties properties;
    private final ProviderBClient client;
    private final IngestionService ingestion;
    private final MatchStore store;
    private final Validator validator;

    public ProviderBPoller(AggregatorProperties properties, ProviderBClient client, IngestionService ingestion,
                           MatchStore store, Validator validator) {
        this.properties = properties;
        this.client = client;
        this.ingestion = ingestion;
        this.store = store;
        this.validator = validator;
    }

    @Scheduled(fixedDelayString = "${aggregator.poll.interval-ms}", initialDelayString = "${aggregator.poll.interval-ms}")
    public void scheduledPoll() {
        if (properties.poll().enabled()) {
            pollOnce();
        }
    }

    /** One poll round for every match mapped to Provider B. Public so tests can drive it step by step. */
    public void pollOnce() {
        for (ProviderLink link : store.providerLinksFor(Providers.PROVIDER_B)) {
            pollScore(link);
            pollCommentary(link);
        }
    }

    private void pollScore(ProviderLink link) {
        try {
            ScoreResponse response = client.fetchScore(link.providerMatchId());
            requireValid(response, link);
            ApplyResult result = ingestion.ingestPolledSnapshot(link.matchId(), Providers.PROVIDER_B, response.snapshot());
            store.recordPollSuccess(link.matchId(), Providers.PROVIDER_B, SCORE);
            log.debug("poll score {}: ({}, {}) {}", link.providerMatchId(), response.snapshot().sequence(),
                    response.snapshot().revision(), result);
        } catch (RuntimeException e) {
            failed(link, SCORE, e);
        }
    }

    private void pollCommentary(ProviderLink link) {
        try {
            CommentaryResponse response = client.fetchCommentary(link.providerMatchId());
            requireValid(response, link);
            PollOutcome outcome = ingestion.ingestPolledCommentary(link.matchId(), Providers.PROVIDER_B, response.items());
            store.recordPollSuccess(link.matchId(), Providers.PROVIDER_B, COMMENTARY);
            log.debug("poll commentary {}: applied={} ignored={}", link.providerMatchId(), outcome.applied(), outcome.ignored());
        } catch (RuntimeException e) {
            failed(link, COMMENTARY, e);
        }
    }

    private void failed(ProviderLink link, String endpoint, RuntimeException e) {
        log.warn("poll {} {} failed, keeping last good state: {}", link.providerMatchId(), endpoint, e.toString());
        try {
            store.recordPollFailure(link.matchId(), Providers.PROVIDER_B, endpoint, e.toString());
        } catch (RuntimeException dbError) {
            log.error("could not record poll failure", dbError);
        }
    }

    private void requireValid(Object response, ProviderLink link) {
        if (response == null) {
            throw new InvalidProviderResponseException("empty body");
        }
        Set<ConstraintViolation<Object>> violations = validator.validate(response);
        if (!violations.isEmpty()) {
            throw new InvalidProviderResponseException(violations.stream()
                    .map(v -> v.getPropertyPath() + " " + v.getMessage()).sorted().collect(Collectors.joining("; ")));
        }
        String providerMatchId = response instanceof ScoreResponse s ? s.providerMatchId()
                : ((CommentaryResponse) response).providerMatchId();
        if (providerMatchId != null && !providerMatchId.equals(link.providerMatchId())) {
            throw new InvalidProviderResponseException("response is for match " + providerMatchId);
        }
    }

    static class InvalidProviderResponseException extends RuntimeException {
        InvalidProviderResponseException(String message) {
            super(message);
        }
    }
}
