package com.opspilot.backend.incident;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

@Repository
public class IncidentRepository {

    private final JdbcTemplate jdbc;

    public IncidentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void upsert(String fingerprint, String alertname, String application,
                       String severity, String status, String summary,
                       String startsAt, String endsAt) {
        jdbc.update("""
                INSERT INTO opspilot.incidents
                    (fingerprint, alertname, application, severity, status, summary, starts_at, ends_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (fingerprint) DO UPDATE SET
                    status     = EXCLUDED.status,
                    ends_at    = EXCLUDED.ends_at,
                    updated_at = now()
                """,
                fingerprint, alertname, application, severity, status, summary, startsAt, endsAt);
    }

    public void recordEvent(String fingerprint, String alertname, String status) {
        jdbc.update("""
                INSERT INTO opspilot.alert_events (fingerprint, alertname, status)
                VALUES (?, ?, ?)
                """, fingerprint, alertname, status);
    }

    public Long findIdByFingerprint(String fingerprint) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM opspilot.incidents WHERE fingerprint = ?", Long.class, fingerprint);
        return ids.isEmpty() ? null : ids.get(0);
    }

    public Map<String, Object> findById(long id) {
        return jdbc.queryForMap("SELECT * FROM opspilot.incidents WHERE id = ?", id);
    }

    public List<Map<String, Object>> eventsForFingerprint(String fingerprint) {
        return jdbc.queryForList("""
                SELECT status, received_at FROM opspilot.alert_events
                WHERE fingerprint = ? ORDER BY id
                """, fingerprint);
    }

    public void saveTriage(long incidentId, String severity, String rootCause, String confidence,
                           String evidence, String recommendations, String rawResponse, String model) {
        jdbc.update("""
                INSERT INTO opspilot.triage_reports
                    (incident_id, severity, root_cause, confidence, evidence, recommendations, raw_response, model)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                incidentId, severity, rootCause, confidence, evidence, recommendations, rawResponse, model);
    }

    public List<Map<String, Object>> triageFor(long incidentId) {
        return jdbc.queryForList("""
                SELECT * FROM opspilot.triage_reports WHERE incident_id = ? ORDER BY id DESC
                """, incidentId);
    }

    public List<Map<String, Object>> recent(int limit) {
        return jdbc.queryForList(
                "SELECT * FROM opspilot.incidents ORDER BY created_at DESC LIMIT ?", limit);
    }

    public List<Map<String, Object>> recentEvents(int limit) {
        return jdbc.queryForList(
                "SELECT * FROM opspilot.alert_events ORDER BY id DESC LIMIT ?", limit);
    }
}
