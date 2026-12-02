# Design

One Spring Boot application (Java 21) with three roles selected by profile: `aggregator`, `provider-a` (push mock) and `provider-b` (poll mock). The aggregator is one process with one PostgreSQL database.

```
provider-a mock ──POST /webhooks/provider-a──┐
                                             ├─> IngestionService ─> MatchStore (SQL) ─> PostgreSQL
provider-b mock <──GET every 2s── Poller ────┘                                              │
clients ──GET /matches/...──> MatchController ─> MatchQueryService (precedence rule) ───────┘
```

## Database choice

PostgreSQL. Each correctness rule becomes one atomic SQL statement:
`INSERT ... ON CONFLICT DO UPDATE ... WHERE (stored.sequence, stored.revision) < (new.sequence, new.revision)`.
Postgres compares the row values natively and makes the decision under the row lock, so the application needs no read-compare-write or locks. It is durable across restarts, has JSONB for raw payload audit, and has Flyway migrations (`db/migration`).

## Data model

State is stored **per provider** and combined only at read time.

| Table | Key | Purpose |
|---|---|---|
| `match` | `match_id` | Client match (`match-1001`), seeded from `application-aggregator.yml` |
| `provider_match` | `(provider, provider_match_id)` | `a-match-1001` / `b-match-1001` → `match-1001`; `priority` = precedence |
| `provider_snapshot` | `(match_id, provider)` | Latest applied scoreboard and its `(sequence, revision)`, provider time, receive time |
| `provider_commentary` | `(match_id, provider, ball_id)` | One row per logical ball at its highest revision; read ordered by `sequence` |
| `push_delivery` | `(provider, delivery_id)` | Webhook idempotency ledger + raw JSONB payload |
| `poll_status` | `(match_id, provider, endpoint)` | Last success/error and consecutive failures per polled endpoint |

Only current state is kept, not a snapshot history. The raw push payloads are the audit trail. `overs` is an opaque string, and `over`/`ball` are stored as given.

**Rules.** A snapshot is written only if its `(sequence, revision)` is lexicographically greater than the stored one *for that provider*. Repeated, delayed and stale snapshots (push or poll) update 0 rows. `occurredAt`/`asOf` are stored but never compared. A ball is upserted by `ballId` and replaced only by a strictly higher `revision`. A late ball lands at its `sequence` position, and gaps are allowed. The score is never held back waiting for a missing ball.

## Idempotency

**Push.** `IngestionService.ingestPush` runs as one transaction:
1. `INSERT INTO push_delivery ... ON CONFLICT DO NOTHING`. Zero rows means a duplicate: answer `duplicate`, change nothing.
2. Apply the snapshot and/or ball with the conditional upserts.
3. Commit, then answer `200`.

A reused `deliveryId` counts as a duplicate even if its body differs, because the contract says `deliveryId` identifies the message. Re-applying an identical payload would be a no-op under the rules anyway; the ledger makes duplicates explicit and stops a different body under an old id from changing state.

**Poll.** There is no message id. An unchanged body re-offers the same tuple and the same `(ballId, revision)` pairs, so nothing is written (not even `receivedAt`).

**Webhook response contract.**

| Response | Meaning | Provider should |
|---|---|---|
| `200 accepted` (+ `applied`/`ignored_not_newer`/`absent` per part) | Committed | stop |
| `200 duplicate` | This `deliveryId` was committed earlier | stop |
| `400` / `422` | Invalid event / unmapped `providerMatchId` | not retry as is |
| `5xx`, timeout, reset | Outcome unknown | retry with the **same** `deliveryId` |

*Crash around the ack:* if the process dies before commit, the transaction rolls back and the retry is processed normally. If it dies after commit but before the response, the provider times out and retries, and the retry gets `200 duplicate`. Each delivery therefore takes effect exactly once, provided the provider retries until it gets a 2xx (at-least-once delivery). The mock does this: same body, exponential backoff.

## Concurrency

Every write is a single conditional upsert. Concurrent updates for one match serialise on the row lock, and the greater tuple or revision wins in any interleaving. Two concurrent copies of one `deliveryId` serialise on the ledger's primary key: the second waits for the first to commit, then returns `duplicate` (or proceeds if the first rolled back). `ConcurrencyTest` covers shuffled concurrent snapshots, 20 copies of one delivery, and 20 concurrent revisions of one ball.

Nothing relies on in-memory state, so ingestion is correct with several instances too. The single-process assumption is only the poller: two instances would both poll, which is still correct but wasteful.

## Push path vs poll path

| | Push (A) | Poll (B) |
|---|---|---|
| Trigger | Provider POSTs `/webhooks/provider-a` | `@Scheduled`, fixed delay 2 s |
| Duplicates | `deliveryId` ledger + rules | rules only |
| Unit of work | one event, one transaction | score and commentary independently |
| Errors | status code to the provider, which retries | logged in `poll_status`; next tick retries; state untouched |
| Provider time | envelope `occurredAt` | `asOf`, per-item `occurredAt` |

Both paths call the same `IngestionService`/`MatchStore` methods, so the rules cannot diverge.

## Provider precedence and conflict handling

**Rule:** providers are ranked by configuration order (A, then B). For each stream (score, commentary), clients see the **highest-ranked provider that has stored data for that stream**. Feeds are never merged, and sequences are never compared across providers.

- A healthy → clients see A. A has sent nothing yet → clients see B. A goes quiet → clients keep A's last good state (allowed by the brief).
- Commentary is not interleaved across providers: ball ids and sequences are provider-specific, so merging would duplicate balls.
- Every response carries `source.provider`, so clients and reviewers can see which feed is served.
- **Extra endpoints:** `?provider=` on `/score` and `/commentary`, and `GET /matches/{id}/providers`. They expose each provider's stored state and poll health for operators and for verifying the poll path, which is otherwise hidden behind primary A.

**Failover (not built):** demote the primary when its latest snapshot is older than a threshold while the secondary advances, or after N consecutive poll failures. Promote it back after a period of freshness (hysteresis). Because state is per provider, switching never mixes sequences.

## Failure recovery

- **Aggregator crash/restart:** all state is in Postgres. Flyway and the registry seed are idempotent, and reads work immediately. The dedup ledger survives, so a pre-crash delivery retried after restart is still a duplicate (`RestartTest`).
- **Provider B error** (503, timeout, refused, malformed body): the poll fails before any write. The last good state stays served, the failure is recorded, and the next tick retries. A malformed response is rejected whole.
- **Provider A outage:** clients keep the last good state. When A recovers, its backlog and retries are absorbed by the rules in any order.
- **Database down:** webhooks return 5xx (providers retry), polls retry, and reads fail. There is no in-memory fallback.

## Caching

None yet. A read is a couple of primary-key lookups and one ordered index scan, served from Postgres memory, and a cache would add invalidation risk without a measured need. The next step would be to build the client JSON per match on the write path after each commit that changed a row, and serve it from Redis or a CDN with a ~1 s TTL. Completed overs change only on corrections, so they cache well.

## First bottleneck

Reads. Many clients polling one live match all hit Postgres through a 10-connection pool. Ingestion is only a few writes per ball. Next comes the single poller thread, which polls matches one after another.

## Hundreds of live matches and heavy reads

- **Reads:** precomputed per-match documents in Redis or a CDN; push updates to clients over SSE/WebSocket through a pub/sub fan-out tier instead of client polling; read replicas.
- **Ingestion:** stateless webhook instances behind a load balancer (the SQL rules are already multi-instance safe). Optionally ack after a durable enqueue to Kafka partitioned by `match_id`, so a slow database stops causing provider retries.
- **Polling:** shard matches across pollers with leases (`SELECT ... FOR UPDATE SKIP LOCKED`), concurrent HTTP calls, per-provider rate limits and jitter.
- **Storage and ops:** partition or archive commentary per match, and prune `push_delivery` after the providers' retry window. Metrics on provider lag (`receivedAt - providerTime`), ignored-update rate, poll failures. Automatic failover.

## Assumptions

- A match is `scheduled` with no score until a provider sends a snapshot. Status comes from the snapshot being served.
- The webhook path is per provider, and the body's `provider` must be `provider-a`. A partly invalid event is rejected whole (`400`).
- Validation is limited to `sequence ≥ 0`, `revision ≥ 1` and a known status. Runs, wickets, overs and ball numbers are not checked against each other.
- A correction may also change a ball's `sequence` or descriptive fields; the highest revision's values are stored.
- Duplicate `ballId`s inside one poll response are applied in sequence order, and the revision rule decides.
- Mappings come from config. Removing one from config does not delete it from the database.
- Mocks are deterministic. Provider A replays `scenarios/provider-a/*.json`. Provider B serves frame *N* on the *N*-th request per endpoint and repeats the last frame; `POST /provider/admin/reset` rewinds it.
