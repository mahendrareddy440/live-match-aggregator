package io.livematch.aggregator.service;

import io.livematch.aggregator.store.MatchStore;
import io.livematch.aggregator.store.StoreModels.MatchRow;
import io.livematch.aggregator.store.StoreModels.PollStatusRow;
import io.livematch.aggregator.store.StoreModels.ProviderLink;
import io.livematch.aggregator.store.StoreModels.StoredCommentary;
import io.livematch.aggregator.store.StoreModels.StoredSnapshot;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Builds the single client view from per-provider state.
 *
 * <p><b>Precedence rule:</b> providers are ranked by configuration order. For each stream (score, commentary)
 * the client sees the highest-ranked provider that has stored data for that stream. Data from two providers is
 * never merged and sequence numbers are never compared across providers. Each provider's data was already
 * filtered by the snapshot / revision rules on the way in.
 */
@Service
public class MatchQueryService {

    private final MatchStore store;

    public MatchQueryService(MatchStore store) {
        this.store = store;
    }

    public record MatchView(MatchRow match, List<ProviderLink> providers, Optional<StoredSnapshot> score) {
    }

    public record CommentaryView(String matchId, String source, List<StoredCommentary> items) {
    }

    public record ProviderStateView(ProviderLink link, Optional<StoredSnapshot> snapshot, int commentaryItems,
                                    List<PollStatusRow> pollStatus) {
    }

    public List<MatchView> listMatches() {
        return store.listMatches().stream().map(this::view).toList();
    }

    public MatchView match(String matchId) {
        return view(requireMatch(matchId));
    }

    /** Score from a specific provider (debugging) or, if provider is null, by the precedence rule. */
    public MatchView match(String matchId, String provider) {
        MatchRow match = requireMatch(matchId);
        List<ProviderLink> links = store.providerLinks(matchId);
        if (provider == null) {
            return view(match);
        }
        requireLinked(links, provider);
        Optional<StoredSnapshot> snapshot = store.snapshots(matchId).stream()
                .filter(s -> s.provider().equals(provider)).findFirst();
        return new MatchView(match, links, snapshot);
    }

    public CommentaryView commentary(String matchId, String provider) {
        requireMatch(matchId);
        List<ProviderLink> links = store.providerLinks(matchId);
        String source;
        if (provider != null) {
            requireLinked(links, provider);
            source = provider;
        } else {
            Set<String> withData = Set.copyOf(store.providersWithCommentary(matchId));
            source = links.stream().map(ProviderLink::provider).filter(withData::contains).findFirst().orElse(null);
        }
        List<StoredCommentary> items = source == null ? List.of() : store.commentary(matchId, source);
        return new CommentaryView(matchId, source, items);
    }

    public List<ProviderStateView> providerStates(String matchId) {
        requireMatch(matchId);
        Map<String, StoredSnapshot> snapshots = store.snapshots(matchId).stream()
                .collect(Collectors.toMap(StoredSnapshot::provider, Function.identity()));
        List<PollStatusRow> poll = store.pollStatus(matchId);
        return store.providerLinks(matchId).stream().map(link -> new ProviderStateView(link,
                Optional.ofNullable(snapshots.get(link.provider())),
                store.countCommentary(matchId, link.provider()),
                poll.stream().filter(p -> p.provider().equals(link.provider())).toList())).toList();
    }

    private MatchView view(MatchRow match) {
        List<ProviderLink> links = store.providerLinks(match.matchId());
        Map<String, StoredSnapshot> snapshots = store.snapshots(match.matchId()).stream()
                .collect(Collectors.toMap(StoredSnapshot::provider, Function.identity()));
        Optional<StoredSnapshot> chosen = links.stream()
                .map(l -> snapshots.get(l.provider())).filter(s -> s != null).findFirst();
        return new MatchView(match, links, chosen);
    }

    private MatchRow requireMatch(String matchId) {
        return store.findMatch(matchId).orElseThrow(() -> new MatchNotFoundException(matchId));
    }

    private static void requireLinked(List<ProviderLink> links, String provider) {
        if (links.stream().noneMatch(l -> l.provider().equals(provider))) {
            throw new IllegalArgumentException("provider '" + provider + "' does not feed this match");
        }
    }
}
