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

CREATE TABLE IF NOT EXISTS opspilot.alert_events (
    id          BIGSERIAL PRIMARY KEY,
    fingerprint TEXT NOT NULL,
    alertname   TEXT NOT NULL,
    status      TEXT NOT NULL,
    received_at TIMESTAMPTZ DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_alert_events_fingerprint ON opspilot.alert_events (fingerprint);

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

CREATE TABLE IF NOT EXISTS opspilot.remediation_proposals (
    id               BIGSERIAL PRIMARY KEY,
    incident_id      BIGINT NOT NULL,
    action           TEXT NOT NULL,
    target           TEXT,
    justification    TEXT,
    risk_level       TEXT,
    status           TEXT NOT NULL DEFAULT 'PENDING',
    proposed_at      TIMESTAMPTZ DEFAULT now(),
    decided_at       TIMESTAMPTZ,
    decided_by       TEXT,
    executed_at      TIMESTAMPTZ,
    execution_result TEXT
);

CREATE TABLE IF NOT EXISTS opspilot.audit_log (
    id         BIGSERIAL PRIMARY KEY,
    actor      TEXT NOT NULL,
    action     TEXT NOT NULL,
    details    TEXT,
    created_at TIMESTAMPTZ DEFAULT now()
);

CREATE TABLE IF NOT EXISTS opspilot.verification_reports (
    id           BIGSERIAL PRIMARY KEY,
    incident_id  BIGINT NOT NULL,
    proposal_id  BIGINT,
    outcome      TEXT,
    evidence     TEXT,
    raw_response TEXT,
    model        TEXT,
    created_at   TIMESTAMPTZ DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_verification_incident ON opspilot.verification_reports (incident_id);

-- Phase 5: the incident report generated after recovery
CREATE TABLE IF NOT EXISTS opspilot.postmortems (
    id           BIGSERIAL PRIMARY KEY,
    incident_id  BIGINT NOT NULL,
    title        TEXT,
    severity     TEXT,
    impact       TEXT,
    root_cause   TEXT,
    resolution   TEXT,
    timeline     TEXT,
    what_worked  TEXT,
    improvements TEXT,
    prevention   TEXT,
    raw_response TEXT,
    model        TEXT,
    created_at   TIMESTAMPTZ DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_postmortem_incident ON opspilot.postmortems (incident_id);
