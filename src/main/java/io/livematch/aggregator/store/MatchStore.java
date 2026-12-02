package io.livematch.aggregator.store;

import io.livematch.aggregator.domain.CommentaryPayload;
import io.livematch.aggregator.domain.MatchStatus;
import io.livematch.aggregator.domain.SnapshotPayload;
import io.livematch.aggregator.store.StoreModels.MatchRow;
import io.livematch.aggregator.store.StoreModels.PollStatusRow;
import io.livematch.aggregator.store.StoreModels.ProviderLink;
import io.livematch.aggregator.store.StoreModels.StoredCommentary;
import io.livematch.aggregator.store.StoreModels.StoredSnapshot;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * All SQL lives here. The ordering rules are enforced by the database in a single statement
 * ({@code INSERT ... ON CONFLICT DO UPDATE ... WHERE <stored is older>}), so concurrent writers for the same
 * match cannot interleave a read-compare-write and lose an update. The row lock taken by ON CONFLICT serialises
 * them; whichever order they commit in, the newest tuple ends up stored.
 */
@Repository
public class MatchStore {

    private final NamedParameterJdbcTemplate jdbc;

    public MatchStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- registry

    public void upsertMatch(String matchId, String name) {
        jdbc.update("""
                INSERT INTO match (match_id, name) VALUES (:matchId, :name)
                ON CONFLICT (match_id) DO UPDATE SET name = EXCLUDED.name
                """, new MapSqlParameterSource().addValue("matchId", matchId).addValue("name", name));
    }

    public void upsertProviderLink(String matchId, String provider, String providerMatchId, int priority) {
        jdbc.update("""
                INSERT INTO provider_match (provider, provider_match_id, match_id, priority)
                VALUES (:provider, :providerMatchId, :matchId, :priority)
                ON CONFLICT (provider, provider_match_id)
                DO UPDATE SET match_id = EXCLUDED.match_id, priority = EXCLUDED.priority
                """, new MapSqlParameterSource()
                .addValue("matchId", matchId).addValue("provider", provider)
                .addValue("providerMatchId", providerMatchId).addValue("priority", priority));
    }

    public Optional<String> resolveMatchId(String provider, String providerMatchId) {
        return jdbc.query("""
                        SELECT match_id FROM provider_match WHERE provider = :provider AND provider_match_id = :pmid
                        """, new MapSqlParameterSource().addValue("provider", provider).addValue("pmid", providerMatchId),
                (rs, i) -> rs.getString(1)).stream().findFirst();
    }

    public List<MatchRow> listMatches() {
        return jdbc.query("SELECT match_id, name FROM match ORDER BY match_id",
                (rs, i) -> new MatchRow(rs.getString("match_id"), rs.getString("name")));
    }

    public Optional<MatchRow> findMatch(String matchId) {
        return jdbc.query("SELECT match_id, name FROM match WHERE match_id = :id",
                        new MapSqlParameterSource("id", matchId),
                        (rs, i) -> new MatchRow(rs.getString("match_id"), rs.getString("name")))
                .stream().findFirst();
    }

    /** Providers for a match, in precedence order. */
    public List<ProviderLink> providerLinks(String matchId) {
        return jdbc.query("""
                        SELECT match_id, provider, provider_match_id, priority FROM provider_match
                        WHERE match_id = :id ORDER BY priority, provider
                        """, new MapSqlParameterSource("id", matchId),
                (rs, i) -> new ProviderLink(rs.getString("match_id"), rs.getString("provider"),
                        rs.getString("provider_match_id"), rs.getInt("priority")));
    }

    public List<ProviderLink> providerLinksFor(String provider) {
        return jdbc.query("""
                        SELECT match_id, provider, provider_match_id, priority FROM provider_match
                        WHERE provider = :provider ORDER BY match_id
                        """, new MapSqlParameterSource("provider", provider),
                (rs, i) -> new ProviderLink(rs.getString("match_id"), rs.getString("provider"),
                        rs.getString("provider_match_id"), rs.getInt("priority")));
    }

    // ---------------------------------------------------------------- push idempotency

    /**
     * Records a push delivery. Returns false if this (provider, deliveryId) was already recorded.
     * A concurrent transaction inserting the same key blocks here until the first one commits or rolls back,
     * so exactly one of them proceeds to apply the payload.
     */
    public boolean claimDelivery(String provider, String deliveryId, String matchId, Instant occurredAt, String payloadJson) {
        int rows = jdbc.update("""
                INSERT INTO push_delivery (provider, delivery_id, match_id, occurred_at, received_at, payload)
                VALUES (:provider, :deliveryId, :matchId, :occurredAt, :receivedAt, CAST(:payload AS JSONB))
                ON CONFLICT (provider, delivery_id) DO NOTHING
                """, new MapSqlParameterSource()
                .addValue("provider", provider).addValue("deliveryId", deliveryId).addValue("matchId", matchId)
                .addValue("occurredAt", ts(occurredAt), Types.TIMESTAMP_WITH_TIMEZONE)
                .addValue("receivedAt", ts(Instant.now()), Types.TIMESTAMP_WITH_TIMEZONE)
                .addValue("payload", payloadJson));
        return rows == 1;
    }

    public int countDeliveries(String provider) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM push_delivery WHERE provider = :p",
                new MapSqlParameterSource("p", provider), Integer.class);
        return n == null ? 0 : n;
    }

    // ---------------------------------------------------------------- snapshot

    /** Stores the snapshot only if (sequence, revision) is strictly newer than the stored one for this provider. */
    public boolean applySnapshot(String matchId, String provider, SnapshotPayload s, Instant sourceTime) {
        int rows = jdbc.update("""
                INSERT INTO provider_snapshot
                    (match_id, provider, sequence, revision, status, innings, runs, wickets, overs, source_time, received_at)
                VALUES
                    (:matchId, :provider, :sequence, :revision, :status, :innings, :runs, :wickets, :overs, :sourceTime, :receivedAt)
                ON CONFLICT (match_id, provider) DO UPDATE SET
                    sequence = EXCLUDED.sequence, revision = EXCLUDED.revision, status = EXCLUDED.status,
                    innings = EXCLUDED.innings, runs = EXCLUDED.runs, wickets = EXCLUDED.wickets,
                    overs = EXCLUDED.overs, source_time = EXCLUDED.source_time, received_at = EXCLUDED.received_at
                WHERE (provider_snapshot.sequence, provider_snapshot.revision) < (EXCLUDED.sequence, EXCLUDED.revision)
                """, new MapSqlParameterSource()
                .addValue("matchId", matchId).addValue("provider", provider)
                .addValue("sequence", s.sequence()).addValue("revision", s.revision())
                .addValue("status", s.status().wire()).addValue("innings", s.innings())
                .addValue("runs", s.runs()).addValue("wickets", s.wickets()).addValue("overs", s.overs())
                .addValue("sourceTime", ts(sourceTime), Types.TIMESTAMP_WITH_TIMEZONE)
                .addValue("receivedAt", ts(Instant.now()), Types.TIMESTAMP_WITH_TIMEZONE));
        return rows == 1;
    }

    public List<StoredSnapshot> snapshots(String matchId) {
        return jdbc.query("SELECT * FROM provider_snapshot WHERE match_id = :id",
                new MapSqlParameterSource("id", matchId), MatchStore::mapSnapshot);
    }

    // ---------------------------------------------------------------- commentary

    /** Stores the ball only if its revision is strictly higher than the stored revision for that ballId. */
    public boolean applyCommentary(String matchId, String provider, CommentaryPayload c, Instant occurredAt) {
        int rows = jdbc.update("""
                INSERT INTO provider_commentary
                    (match_id, provider, ball_id, sequence, revision, innings, over_no, ball_no, text, occurred_at, received_at)
                VALUES
                    (:matchId, :provider, :ballId, :sequence, :revision, :innings, :over, :ball, :text, :occurredAt, :receivedAt)
                ON CONFLICT (match_id, provider, ball_id) DO UPDATE SET
                    sequence = EXCLUDED.sequence, revision = EXCLUDED.revision, innings = EXCLUDED.innings,
                    over_no = EXCLUDED.over_no, ball_no = EXCLUDED.ball_no, text = EXCLUDED.text,
                    occurred_at = EXCLUDED.occurred_at, received_at = EXCLUDED.received_at
                WHERE provider_commentary.revision < EXCLUDED.revision
                """, new MapSqlParameterSource()
                .addValue("matchId", matchId).addValue("provider", provider).addValue("ballId", c.ballId())
                .addValue("sequence", c.sequence()).addValue("revision", c.revision())
                .addValue("innings", c.innings()).addValue("over", c.over()).addValue("ball", c.ball())
                .addValue("text", c.text())
                .addValue("occurredAt", ts(occurredAt), Types.TIMESTAMP_WITH_TIMEZONE)
                .addValue("receivedAt", ts(Instant.now()), Types.TIMESTAMP_WITH_TIMEZONE));
        return rows == 1;
    }

    /** Commentary for one provider, ordered by the provider's sequence (ballId breaks ties deterministically). */
    public List<StoredCommentary> commentary(String matchId, String provider) {
        return jdbc.query("""
                        SELECT * FROM provider_commentary WHERE match_id = :id AND provider = :provider
                        ORDER BY sequence, ball_id
                        """, new MapSqlParameterSource().addValue("id", matchId).addValue("provider", provider),
                MatchStore::mapCommentary);
    }

    /** Providers that have at least one commentary item for the match. */
    public List<String> providersWithCommentary(String matchId) {
        return jdbc.query("SELECT DISTINCT provider FROM provider_commentary WHERE match_id = :id",
                new MapSqlParameterSource("id", matchId), (rs, i) -> rs.getString(1));
    }

    public int countCommentary(String matchId, String provider) {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM provider_commentary WHERE match_id = :id AND provider = :provider",
                new MapSqlParameterSource().addValue("id", matchId).addValue("provider", provider), Integer.class);
        return n == null ? 0 : n;
    }

    // ---------------------------------------------------------------- poll health

    public void recordPollSuccess(String matchId, String provider, String endpoint) {
        jdbc.update("""
                INSERT INTO poll_status (match_id, provider, endpoint, last_success_at, consecutive_failures)
                VALUES (:matchId, :provider, :endpoint, :now, 0)
                ON CONFLICT (match_id, provider, endpoint)
                DO UPDATE SET last_success_at = EXCLUDED.last_success_at, consecutive_failures = 0
                """, pollParams(matchId, provider, endpoint));
    }

    public void recordPollFailure(String matchId, String provider, String endpoint, String error) {
        jdbc.update("""
                INSERT INTO poll_status (match_id, provider, endpoint, last_error_at, last_error, consecutive_failures)
                VALUES (:matchId, :provider, :endpoint, :now, :error, 1)
                ON CONFLICT (match_id, provider, endpoint)
                DO UPDATE SET last_error_at = EXCLUDED.last_error_at, last_error = EXCLUDED.last_error,
                              consecutive_failures = poll_status.consecutive_failures + 1
                """, pollParams(matchId, provider, endpoint).addValue("error", truncate(error, 500)));
    }

    public List<PollStatusRow> pollStatus(String matchId) {
        return jdbc.query("SELECT * FROM poll_status WHERE match_id = :id ORDER BY provider, endpoint",
                new MapSqlParameterSource("id", matchId),
                (rs, i) -> new PollStatusRow(rs.getString("provider"), rs.getString("endpoint"),
                        instant(rs, "last_success_at"), instant(rs, "last_error_at"),
                        rs.getString("last_error"), rs.getInt("consecutive_failures")));
    }

    // ---------------------------------------------------------------- helpers

    private static MapSqlParameterSource pollParams(String matchId, String provider, String endpoint) {
        return new MapSqlParameterSource()
                .addValue("matchId", matchId).addValue("provider", provider).addValue("endpoint", endpoint)
                .addValue("now", ts(Instant.now()), Types.TIMESTAMP_WITH_TIMEZONE);
    }

    private static StoredSnapshot mapSnapshot(ResultSet rs, int i) throws SQLException {
        return new StoredSnapshot(rs.getString("match_id"), rs.getString("provider"), rs.getLong("sequence"),
                rs.getInt("revision"), MatchStatus.fromWire(rs.getString("status")), rs.getInt("innings"),
                rs.getInt("runs"), rs.getInt("wickets"), rs.getString("overs"),
                instant(rs, "source_time"), instant(rs, "received_at"));
    }

    private static StoredCommentary mapCommentary(ResultSet rs, int i) throws SQLException {
        return new StoredCommentary(rs.getString("provider"), rs.getString("ball_id"), rs.getLong("sequence"),
                rs.getInt("revision"), rs.getInt("innings"), rs.getInt("over_no"), rs.getInt("ball_no"),
                rs.getString("text"), instant(rs, "occurred_at"), instant(rs, "received_at"));
    }

    private static OffsetDateTime ts(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime odt = rs.getObject(column, OffsetDateTime.class);
        return odt == null ? null : odt.toInstant();
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
