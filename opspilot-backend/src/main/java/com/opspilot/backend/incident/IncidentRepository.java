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

    public Map<String, Object> latestTriageFor(long incidentId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT * FROM opspilot.triage_reports WHERE incident_id = ?
                ORDER BY id DESC LIMIT 1
                """, incidentId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public boolean hasPendingProposal(long incidentId) {
        return !jdbc.queryForList("""
                SELECT id FROM opspilot.remediation_proposals
                WHERE incident_id = ? AND status = 'PENDING'
                """, Long.class, incidentId).isEmpty();
    }

    public long saveProposal(long incidentId, String action, String target,
                             String justification, String riskLevel) {
        return jdbc.queryForObject("""
                INSERT INTO opspilot.remediation_proposals
                    (incident_id, action, target, justification, risk_level)
                VALUES (?, ?, ?, ?, ?) RETURNING id
                """, Long.class, incidentId, action, target, justification, riskLevel);
    }

    public Map<String, Object> proposalById(long id) {
        return jdbc.queryForMap("SELECT * FROM opspilot.remediation_proposals WHERE id = ?", id);
    }

    public List<Map<String, Object>> pendingProposals() {
        return jdbc.queryForList("""
                SELECT * FROM opspilot.remediation_proposals
                WHERE status = 'PENDING' ORDER BY id
                """);
    }

    public List<Map<String, Object>> proposalsForIncident(long incidentId) {
        return jdbc.queryForList("""
                SELECT * FROM opspilot.remediation_proposals
                WHERE incident_id = ? ORDER BY id
                """, incidentId);
    }

    public void decideProposal(long id, String status, String decidedBy) {
        jdbc.update("""
                UPDATE opspilot.remediation_proposals
                SET status = ?, decided_by = ?, decided_at = now()
                WHERE id = ?
                """, status, decidedBy, id);
    }

    public void markExecuted(long id, String status, String result) {
        jdbc.update("""
                UPDATE opspilot.remediation_proposals
                SET status = ?, execution_result = ?, executed_at = now()
                WHERE id = ?
                """, status, result, id);
    }

    public boolean executedRecentlyFor(String application) {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM opspilot.remediation_proposals p
                JOIN opspilot.incidents i ON i.id = p.incident_id
                WHERE i.application = ? AND p.status = 'EXECUTED'
                  AND p.executed_at > now() - interval '3 minutes'
                """, Long.class, application);
        return count != null && count > 0;
    }

    public void saveVerification(long incidentId, Long proposalId, String outcome,
                                 String evidence, String rawResponse, String model) {
        jdbc.update("""
                INSERT INTO opspilot.verification_reports
                    (incident_id, proposal_id, outcome, evidence, raw_response, model)
                VALUES (?, ?, ?, ?, ?, ?)
                """, incidentId, proposalId, outcome, evidence, rawResponse, model);
    }

    public List<Map<String, Object>> verificationsFor(long incidentId) {
        return jdbc.queryForList("""
                SELECT * FROM opspilot.verification_reports
                WHERE incident_id = ? ORDER BY id DESC
                """, incidentId);
    }

    // ===== Phase 5: postmortems =====

    public void savePostmortem(long incidentId, String title, String severity, String impact,
                               String rootCause, String resolution, String timeline,
                               String whatWorked, String improvements, String prevention,
                               String rawResponse, String model) {
        jdbc.update("""
                INSERT INTO opspilot.postmortems
                    (incident_id, title, severity, impact, root_cause, resolution,
                     timeline, what_worked, improvements, prevention, raw_response, model)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                incidentId, title, severity, impact, rootCause, resolution,
                timeline, whatWorked, improvements, prevention, rawResponse, model);
    }

    public List<Map<String, Object>> postmortemsFor(long incidentId) {
        return jdbc.queryForList("""
                SELECT * FROM opspilot.postmortems
                WHERE incident_id = ? ORDER BY id DESC
                """, incidentId);
    }

    public boolean hasPostmortem(long incidentId) {
        return !jdbc.queryForList("""
                SELECT id FROM opspilot.postmortems WHERE incident_id = ?
                """, Long.class, incidentId).isEmpty();
    }

    public void audit(String actor, String action, String details) {
        jdbc.update("""
                INSERT INTO opspilot.audit_log (actor, action, details)
                VALUES (?, ?, ?)
                """, actor, action, details);
    }

    public List<Map<String, Object>> recentAudit(int limit) {
        return jdbc.queryForList(
                "SELECT * FROM opspilot.audit_log ORDER BY id DESC LIMIT ?", limit);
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
