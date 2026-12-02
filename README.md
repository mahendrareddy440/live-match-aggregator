# Live Match Data Aggregator

Ingests one live cricket match from two mock providers, one push (webhooks) and one poll (HTTP), stores it durably in PostgreSQL, and serves a single client view through a read API.

- **Aggregator**: Spring Boot 3.5 / Java 21, PostgreSQL 16, Flyway, plain SQL via `JdbcTemplate`
- **Provider A mock** (push): replays a scripted webhook timeline into the aggregator
- **Provider B mock** (poll): serves a scripted, evolving match over HTTP, including unchanged, stale and `503` responses

The key decisions and assumptions are summarised below. **[DESIGN.md](DESIGN.md)** covers them in full, along with scaling and failure handling.

## Key design decisions

- **The database enforces the ordering rules.** Each snapshot and ball is written with one `INSERT ... ON CONFLICT DO UPDATE ... WHERE stored (sequence, revision) < incoming`. A delayed, repeated, stale or concurrent update can never overwrite newer data. No application locks are involved, and the rules survive restarts.
- **Push idempotency.** `(provider, deliveryId)` is recorded **in the same transaction** as the state change. A retry, even one after a crash or restart, is answered `200 {"result":"duplicate"}` and changes nothing.
- **Poll idempotency.** This comes from the same tuple and revision rules. An unchanged or stale poll writes nothing, and a provider error writes nothing, so the last good state stays served.
- **State is stored per provider.** Client view: a configured primary provider (A) wins for each stream whenever it has data; otherwise B is served. Sequences are never compared across providers, and every response says which provider it came from (`source`).
- **PostgreSQL + Flyway, plain SQL (`JdbcTemplate`).** The SQL that carries the correctness guarantees is explicit and reviewable.
- **One jar, three roles** (aggregator, push mock, poll mock) selected by Spring profile. Both mocks are scripted and deterministic.

## Assumptions

- The client match id is `match-1001`, mapped from `a-match-1001` (Provider A) and `b-match-1001` (Provider B) in `application-aggregator.yml`. Provider A is primary.
- A match reports `scheduled` with `score: null` until any provider sends a snapshot.
- Webhook path `POST /webhooks/provider-a`. A reused `deliveryId` is a duplicate even if the body differs. An invalid event is rejected whole with `400`, and an unmapped `providerMatchId` with `422`.
- Poll interval 2 s. Score and commentary are polled independently.
- Runs, wickets, overs and ball numbers are stored as given and never cross-validated.
- Correctness holds with several aggregator instances, except that each instance would also poll (still correct, just redundant). This deliverable assumes one process.

## Prerequisites

- Docker with Compose v2 (Docker Desktop, or Docker Engine on Linux)
- Free ports: `8080` (aggregator), `8082` (Provider B mock), `5433` (PostgreSQL)
- Optional, only to run outside Docker: JDK 21 and Maven 3.9+

## Quick start (Docker)

```bash
docker compose up --build
```

This starts:

| Service | Port | What it does |
|---|---|---|
| `postgres` | 5433 → 5432 | Database (named volume `pgdata`) |
| `provider-b` | 8082 | Mock polling provider |
| `aggregator` | 8080 | Ingestion and client read API; polls `provider-b` every 2 s |
| `provider-a` | none | Once the aggregator is healthy, pushes the `worked-example` scenario (9 webhooks, 1 s apart), then exits |

About 20 seconds after the aggregator is up, both scripts have played out. `provider-a` exiting with code 0 is expected. Then try:

```bash
curl -s localhost:8080/matches
curl -s localhost:8080/matches/match-1001
curl -s localhost:8080/matches/match-1001/score
curl -s localhost:8080/matches/match-1001/commentary
```

Expected final client view (Provider A is the primary provider):

- score `11/1` in `1.1` overs, status `innings_break`, `source.provider = provider-a`, tuple `(5, 1)`
- commentary `b1, b2, b3, b4` in sequence order, with `b2` at revision 2: "out, review stays out"

Look at each provider and the poll health (the `503` the mock served is recorded there):

```bash
curl -s localhost:8080/matches/match-1001/providers
curl -s "localhost:8080/matches/match-1001/score?provider=provider-b"
curl -s "localhost:8080/matches/match-1001/commentary?provider=provider-b"
```

Watch the scenario outcome per step (`applied` / `ignored_not_newer` / `duplicate`):

```bash
docker compose logs provider-a
docker compose logs aggregator | grep -E "push|poll"
```

### Verify the behaviours by hand

```bash
# Replay the whole push scenario: every delivery is answered "duplicate", state is unchanged
docker compose run --rm provider-a

# Restart the aggregator against the same database: state is still served
docker compose restart aggregator
curl -s localhost:8080/matches/match-1001/commentary

# Rewind the Provider B script (the next polls replay it from frame 1; stale frames are ignored)
curl -s -X POST localhost:8082/provider/admin/reset

# Send your own webhook
curl -s -X POST localhost:8080/webhooks/provider-a -H 'Content-Type: application/json' -d '{
  "provider": "provider-a", "deliveryId": "manual-1", "occurredAt": "2026-10-22T14:05:00Z",
  "providerMatchId": "a-match-1001",
  "snapshot": {"sequence": 6, "revision": 1, "status": "live", "innings": 2, "runs": 0, "wickets": 0, "overs": "0.0"},
  "commentary": {"ballId": "inn2-0.1", "sequence": 6, "revision": 1, "innings": 2, "over": 0, "ball": 1, "text": "Dot ball."}
}'
# ...and again: {"result":"duplicate", ...}

# Call the mock provider directly (each call advances its script)
curl -s localhost:8082/provider/matches/b-match-1001/score
curl -s localhost:8082/provider/matches/b-match-1001/commentary

# Start from an empty database
docker compose down -v
```

## Running the tests

The tests run against a real PostgreSQL started by Testcontainers, so **Docker must be running**.

With JDK 21 and Maven installed:

```bash
mvn test
```

Without Java installed (Maven in a container, using the host's Docker for Testcontainers). On macOS or Linux:

```bash
docker run --rm -v "$PWD":/src -w /src -v /var/run/docker.sock:/var/run/docker.sock \
  --add-host=host.docker.internal:host-gateway -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  maven:3.9-eclipse-temurin-21 mvn -B test
```

On Windows (PowerShell, Docker Desktop):

```powershell
docker run --rm -v "${PWD}:/src" -w /src -v /var/run/docker.sock:/var/run/docker.sock --add-host=host.docker.internal:host-gateway -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal maven:3.9-eclipse-temurin-21 mvn -B test
```

The suite has 21 tests and takes about a minute, mostly container start-up.

| Requirement | Test |
|---|---|
| Ordered ingestion | `PushIngestionTest.orderedIngestion`, `workedExample` |
| Duplicate push delivery | `PushIngestionTest.duplicateDelivery`, `duplicateDeliveryIdWithDifferentBody`, `ConcurrencyTest.concurrentDuplicates` |
| Older snapshot after a newer one, late ball still in sequence order | `PushIngestionTest.olderSnapshotArrivesLate`, `workedExample` |
| Commentary correction | `PushIngestionTest.commentaryCorrection`, `ConcurrencyTest.concurrentCorrections` |
| Snapshot tuple rule, score correction `(4,2)` | `PushIngestionTest.snapshotTupleRule` |
| Repeated identical polls | `PollIngestionTest.pollTimeline` (polls 2, 9, 10) |
| Stale poll | `PollIngestionTest.pollTimeline` (poll 6 score, poll 8 commentary) |
| Provider error leaves last good state | `PollIngestionTest.pollTimeline` (poll 4, `503`), `providerUnreachable` |
| Restart against the same database | `RestartTest.restart` |
| Concurrent updates for one match | `ConcurrencyTest` |
| Precedence between providers | `PrecedenceTest.primaryWins` |
| Push generator end to end, replay idempotency | `ProviderAScenarioTest.generatorScenario` |
| Read API: empty match, unknown id, validation | `ReadApiTest`, `PushIngestionTest.invalidWebhooks` |

`PollIngestionTest` starts the real Provider B mock in-process and drives the poller one tick at a time. `ProviderAScenarioTest` runs the real Provider A generator over HTTP.

## Running without Docker for the app

```bash
docker compose up -d postgres            # or point spring.datasource.* at your own PostgreSQL
mvn -DskipTests package

java -jar target/live-match-aggregator.jar --spring.profiles.active=provider-b    # :8082
java -jar target/live-match-aggregator.jar --spring.profiles.active=aggregator    # :8080
java -jar target/live-match-aggregator.jar --spring.profiles.active=provider-a    # pushes, then exits
```

Useful overrides (command-line `--key=value` or environment variables):

| Property | Default | |
|---|---|---|
| `spring.datasource.url` | `jdbc:postgresql://localhost:5433/livematch` | aggregator DB |
| `aggregator.poll.enabled` / `interval-ms` | `true` / `2000` | poller |
| `aggregator.poll.provider-b-base-url` | `http://localhost:8082` | where Provider B is |
| `provider-a.webhook-url` | `http://localhost:8080/webhooks/provider-a` | where the generator posts |
| `provider-a.scenario` | `worked-example` | classpath name or a path to a `.json` file |
| `provider-a.step-delay-ms` | `300` | pause between webhooks |
| `provider-b.scenario` | `default` | classpath name or a path to a `.json` file |

The match and the provider id mapping (`a-match-1001`, `b-match-1001` → `match-1001`), plus the provider precedence order, are configured in `src/main/resources/application-aggregator.yml`.

## API

### Client API (aggregator, port 8080)

| Method and path | Response |
|---|---|
| `GET /matches` | `[{matchId, name, status, score}]`. `score` is null until a snapshot exists. |
| `GET /matches/{id}` | `{matchId, name, status, score: {innings, runs, wickets, overs, source}, providers}` |
| `GET /matches/{id}/score` | `{matchId, status, innings, runs, wickets, overs, source: {provider, sequence, revision, providerTime, receivedAt}}` |
| `GET /matches/{id}/commentary` | `{matchId, source, items: [{ballId, sequence, revision, innings, over, ball, text, occurredAt}]}` in `sequence` order |
| `GET /matches/{id}/providers` | Per-provider stored snapshot, commentary count, and poll health (operational) |

`?provider=provider-a|provider-b` on `/score` and `/commentary` returns that provider's stored data instead of applying the precedence rule.

Errors: unknown match → `404 {"error":"match_not_found"}`. An unknown `?provider=` → `400`.

### Webhook (Provider A → aggregator)

`POST /webhooks/provider-a`, with the body as in the assignment. `snapshot` and `commentary` are each optional, but not both.

| Response | Meaning |
|---|---|
| `200 {"result":"accepted","snapshot":"applied\|ignored_not_newer\|absent","commentary":...}` | Committed |
| `200 {"result":"duplicate"}` | This `deliveryId` was already committed; nothing changed |
| `400` | Invalid event (do not retry) |
| `422` | Unknown `providerMatchId` (do not retry until it is configured) |
| `5xx` / timeout | Unknown outcome: retry with the same `deliveryId` |

See DESIGN.md → "Webhook response contract" for crash semantics.

### Provider B mock (port 8082)

| | |
|---|---|
| `GET /provider/matches/{id}/score` | Next frame of the score script |
| `GET /provider/matches/{id}/commentary` | Next frame of the commentary script (full list) |
| `POST /provider/admin/reset` | Rewind all scripts |
| `GET /provider/admin/state` | Request count per endpoint |

Default script (`src/main/resources/scenarios/provider-b/default.json`). Poll *N* gets frame *N*, and the last frame repeats:

| Poll | Score | Commentary |
|---|---|---|
| 1 | `(10,1)` 4/0 | ball 100 |
| 2 | unchanged | unchanged |
| 3 | newer `(11,1)` 4/1 | new ball 101 |
| 4 | `503` | `503` |
| 5 | `(13,1)` 10/1 | 100, 101, 103 (gap at 102) |
| 6 | **stale** `(12,1)` with the newest `asOf` | late ball 102, 101 corrected to rev 2 |
| 7 | correction `(13,2)` 11/1 | unchanged |
| 8+ | `(14,1)` innings_break | stale: 101 back at rev 1 (ignored) |

### Provider A scenario

`src/main/resources/scenarios/provider-a/worked-example.json` holds steps 1–6 of the assignment's worked example (ordered, repeated `deliveryId`, out-of-order, delayed older snapshot, correction). It then adds a score correction `(4,2)`, a status-only snapshot, and a late lower revision of `b2` that must be ignored. Each step's `note` says what it exercises.

## Project layout

```
src/main/java/io/livematch/
  LiveMatchApplication.java          one jar, role chosen by Spring profile
  aggregator/
    config/     match registry (config → DB), properties
    push/       webhook controller + event DTO
    poll/       Provider B HTTP client + scheduled poller
    service/    IngestionService (rules, transactions), MatchQueryService (precedence)
    store/      MatchStore: all SQL, conditional upserts
    api/        client read API + error mapping
  mock/providera/   scripted webhook generator (with retry)
  mock/providerb/   scripted polling endpoints
src/main/resources/
  db/migration/V1__init.sql
  scenarios/provider-a/*.json, scenarios/provider-b/*.json
src/test/java/io/livematch/   integration tests (Testcontainers PostgreSQL)
```
