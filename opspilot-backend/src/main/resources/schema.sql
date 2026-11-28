CREATE SCHEMA IF NOT EXISTS opspilot;

CREATE TABLE IF NOT EXISTS opspilot.incidents (
    id          BIGSERIAL PRIMARY KEY,
    fingerprint TEXT UNIQUE NOT NULL,
    alertname   TEXT NOT NULL,
    application TEXT,
    severity    TEXT,
    status      TEXT NOT NULL,          -- firing | resolved
    summary     TEXT,
    starts_at   TEXT,                   -- stored raw: Alertmanager emits nanosecond
    ends_at     TEXT,                   -- timestamps; TEXT avoids precision bugs
    created_at  TIMESTAMPTZ DEFAULT now(),
    updated_at  TIMESTAMPTZ DEFAULT now()
);
