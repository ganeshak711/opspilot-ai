CREATE SCHEMA IF NOT EXISTS opspilot;

CREATE TABLE IF NOT EXISTS opspilot.incidents (
    id          BIGSERIAL PRIMARY KEY,
    fingerprint TEXT UNIQUE NOT NULL,
    alertname   TEXT NOT NULL,
    application TEXT,
    severity    TEXT,
    status      TEXT NOT NULL,
    summary     TEXT,
    starts_at   TEXT,
    ends_at     TEXT,
    created_at  TIMESTAMPTZ DEFAULT now(),
    updated_at  TIMESTAMPTZ DEFAULT now()
);

-- Append-only: one row per webhook notification, never updated.
CREATE TABLE IF NOT EXISTS opspilot.alert_events (
    id          BIGSERIAL PRIMARY KEY,
    fingerprint TEXT NOT NULL,
    alertname   TEXT NOT NULL,
    status      TEXT NOT NULL,
    received_at TIMESTAMPTZ DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_alert_events_fingerprint ON opspilot.alert_events (fingerprint);

-- One row per AI investigation.
CREATE TABLE IF NOT EXISTS opspilot.triage_reports (
    id              BIGSERIAL PRIMARY KEY,
    incident_id     BIGINT NOT NULL,
    severity        TEXT,
    root_cause      TEXT,
    confidence      TEXT,
    evidence        TEXT,
    recommendations TEXT,
    raw_response    TEXT,
    model           TEXT,
    created_at      TIMESTAMPTZ DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_triage_incident ON opspilot.triage_reports (incident_id);
