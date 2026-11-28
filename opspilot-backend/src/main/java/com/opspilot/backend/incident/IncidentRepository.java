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

    public List<Map<String, Object>> recent(int limit) {
        return jdbc.queryForList(
                "SELECT * FROM opspilot.incidents ORDER BY created_at DESC LIMIT ?", limit);
    }

    public Map<String, Object> byFingerprint(String fingerprint) {
        return jdbc.queryForMap(
                "SELECT * FROM opspilot.incidents WHERE fingerprint = ?", fingerprint);
    }
}
