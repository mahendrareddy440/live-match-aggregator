-- Client-facing matches. Seeded from configuration at startup (MatchRegistrySeeder).
CREATE TABLE match (
    match_id    TEXT PRIMARY KEY,
    name        TEXT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Provider match id -> client match id. priority is the precedence rule (lower wins).
CREATE TABLE provider_match (
    provider           TEXT    NOT NULL,
    provider_match_id  TEXT    NOT NULL,
    match_id           TEXT    NOT NULL REFERENCES match (match_id),
    priority           INT     NOT NULL,
    PRIMARY KEY (provider, provider_match_id),
    UNIQUE (match_id, provider)
);

-- Latest applied scoreboard per (match, provider). Only replaced by a strictly newer (sequence, revision).
CREATE TABLE provider_snapshot (
    match_id     TEXT        NOT NULL REFERENCES match (match_id),
    provider     TEXT        NOT NULL,
    sequence     BIGINT      NOT NULL,
    revision     INT         NOT NULL,
    status       TEXT        NOT NULL CHECK (status IN ('scheduled', 'live', 'innings_break', 'completed', 'abandoned')),
    innings      INT         NOT NULL,
    runs         INT         NOT NULL,
    wickets      INT         NOT NULL,
    overs        TEXT        NOT NULL,
    source_time  TIMESTAMPTZ,            -- provider-side time (push occurredAt / poll asOf); informational only
    received_at  TIMESTAMPTZ NOT NULL,   -- when we applied it
    PRIMARY KEY (match_id, provider)
);

-- One row per logical ball per provider. Only replaced by a strictly higher revision.
CREATE TABLE provider_commentary (
    match_id     TEXT        NOT NULL REFERENCES match (match_id),
    provider     TEXT        NOT NULL,
    ball_id      TEXT        NOT NULL,
    sequence     BIGINT      NOT NULL,
    revision     INT         NOT NULL,
    innings      INT         NOT NULL,
    over_no      INT         NOT NULL,
    ball_no      INT         NOT NULL,
    text         TEXT        NOT NULL,
    occurred_at  TIMESTAMPTZ,
    received_at  TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (match_id, provider, ball_id)
);

CREATE INDEX provider_commentary_order_idx ON provider_commentary (match_id, provider, sequence, ball_id);

-- Push idempotency ledger. Inserted in the same transaction as the state change it caused.
CREATE TABLE push_delivery (
    provider      TEXT        NOT NULL,
    delivery_id   TEXT        NOT NULL,
    match_id      TEXT        NOT NULL REFERENCES match (match_id),
    occurred_at   TIMESTAMPTZ,
    received_at   TIMESTAMPTZ NOT NULL,
    payload       JSONB       NOT NULL,
    PRIMARY KEY (provider, delivery_id)
);

-- Health of each polled endpoint, for observability (/matches/{id}/providers).
CREATE TABLE poll_status (
    match_id              TEXT        NOT NULL REFERENCES match (match_id),
    provider              TEXT        NOT NULL,
    endpoint              TEXT        NOT NULL,
    last_success_at       TIMESTAMPTZ,
    last_error_at         TIMESTAMPTZ,
    last_error            TEXT,
    consecutive_failures  INT         NOT NULL DEFAULT 0,
    PRIMARY KEY (match_id, provider, endpoint)
);
