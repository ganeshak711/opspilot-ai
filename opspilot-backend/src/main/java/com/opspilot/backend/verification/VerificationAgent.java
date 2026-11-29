package com.opspilot.backend.verification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opspilot.backend.incident.IncidentRepository;
import com.opspilot.backend.llm.GeminiClient;
import com.opspilot.backend.postmortem.PostmortemAgent;
import com.opspilot.backend.triage.EvidenceGatherer;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Verifies whether an executed remediation action actually recovered the
 * incident. Runs AFTER a delay so the action's own transient blip clears.
 * Read-only by design: NOT_RECOVERED escalates to humans — no auto-retries.
 * On RECOVERED, chains the PostmortemAgent (once per incident).
 */
@Component
public class VerificationAgent {

    private static final Logger log = LoggerFactory.getLogger(VerificationAgent.class);

    private final GeminiClient gemini;
    private final EvidenceGatherer evidence;
    private final IncidentRepository incidents;
    private final PostmortemAgent postmortemAgent;
    private final ObjectMapper mapper = new ObjectMapper();

    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "opspilot-verifier");
                t.setDaemon(true);
                return t;
            });

    public VerificationAgent(GeminiClient gemini, EvidenceGatherer evidence,
                             IncidentRepository incidents, PostmortemAgent postmortemAgent) {
        this.gemini = gemini;
        this.evidence = evidence;
        this.incidents = incidents;
        this.postmortemAgent = postmortemAgent;
    }

    public void scheduleVerification(long incidentId, long proposalId, long delaySeconds) {
        log.info("[OPSPILOT] VERIFICATION scheduled: incident {} in {}s", incidentId, delaySeconds);
        scheduler.schedule(() -> {
            try {
                verify(incidentId, proposalId);
            } catch (Exception e) {
                log.error("[OPSPILOT] VERIFICATION failed for incident {}: {}",
                        incidentId, e.getMessage(), e);
                incidents.audit("AI:verification", "VERIFICATION_FAILED",
                        "incident " + incidentId + ": " + e.getMessage());
            }
        }, delaySeconds, TimeUnit.SECONDS);
    }

    public Map<String, Object> verify(long incidentId, Long proposalId) {
        Map<String, Object> incident = incidents.findById(incidentId);
        Map<String, Object> diagnosis = incidents.latestTriageFor(incidentId);
        Map<String, Object> proposal =
                (proposalId != null) ? incidents.proposalById(proposalId) : null;

        String application = String.valueOf(incident.get("application"));
        Map<String, String> metrics = evidence.gather(application);

        String prompt = buildPrompt(incident, diagnosis, proposal, metrics);
        log.info("[OPSPILOT] VERIFICATION running: incident {} ...", incidentId);
        long start = System.currentTimeMillis();
        String raw = gemini.complete(prompt);
        long elapsed = System.currentTimeMillis() - start;

        JsonNode node = parseJson(raw);
        String outcome         = node.path("outcome").asText("INCONCLUSIVE");
        String evidenceSummary = node.path("evidence_summary").asText("");
        String nextStep        = node.path("recommended_next_step").asText("");

        incidents.saveVerification(incidentId, proposalId, outcome,
                evidenceSummary, raw, gemini.getModel());
        incidents.audit("AI:verification", "VERIFICATION_" + outcome,
                "incident " + incidentId + ": " + evidenceSummary);
        log.info("[OPSPILOT] VERIFICATION {}: incident {} — {} ({}ms)",
                outcome, incidentId, evidenceSummary, elapsed);

        if ("NOT_RECOVERED".equals(outcome)) {
            log.warn("[OPSPILOT] Incident {} NOT recovered after remediation — human attention required",
                    incidentId);
            incidents.audit("AI:verification", "ESCALATION_SUGGESTED",
                    "incident " + incidentId + " not recovered; on-call should review");
        }

        // Phase 5: close the incident's story — auto-postmortem on recovery
        if ("RECOVERED".equals(outcome) && !incidents.hasPostmortem(incidentId)) {
            try {
                postmortemAgent.generate(incidentId);
            } catch (Exception e) {
                log.error("[OPSPILOT] Auto-postmortem failed for incident {}: {}",
                        incidentId, e.getMessage());
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("incident_id", incidentId);
        result.put("proposal_id", proposalId);
        result.put("outcome", outcome);
        result.put("evidence_summary", evidenceSummary);
        result.put("recommended_next_step", nextStep);
        result.put("elapsed_ms", elapsed);
        return result;
    }

    private String buildPrompt(Map<String, Object> incident,
                               Map<String, Object> diagnosis,
                               Map<String, Object> proposal,
                               Map<String, String> metrics) {
        StringBuilder sb = new StringBuilder();
        sb.append("""
                You are OpsPilot's verification agent. A remediation action was executed for the incident below. Determine whether the incident has RECOVERED.

                Respond ONLY as JSON:
                {"outcome": "RECOVERED or NOT_RECOVERED or INCONCLUSIVE", "evidence_summary": "...", "recommended_next_step": "..."}

                Rules:
                - Judge the CURRENT state of the service, not its history.
                - Rate metrics use rolling windows: the 5m error rate may still contain errors from BEFORE the action executed. Prefer the 1m rates and the instant gauges (service_up, db_pool_active, db_pool_pending) to judge the present.
                - RECOVERED: service_up is 1, pool not saturated, 1m error rate near zero.
                - NOT_RECOVERED: the original failure signature is still present NOW.
                - INCONCLUSIVE: evidence is mixed or unavailable.
                - Cite specific metric values in evidence_summary.

                """);
        sb.append("INCIDENT:\n");
        sb.append("- alertname: ").append(incident.get("alertname")).append("\n");
        sb.append("- application: ").append(incident.get("application")).append("\n");
        sb.append("- summary: ").append(incident.get("summary")).append("\n\n");

        sb.append("AI DIAGNOSIS AT TRIAGE TIME:\n");
        if (diagnosis == null) {
            sb.append("- none on record\n");
        } else {
            sb.append("- severity: ").append(diagnosis.get("severity")).append("\n");
            sb.append("- root cause: ").append(diagnosis.get("root_cause")).append("\n");
            sb.append("- evidence then: ").append(diagnosis.get("evidence")).append("\n");
        }
        sb.append("\n");

        sb.append("EXECUTED ACTION:\n");
        if (proposal == null) {
            sb.append("- none recorded — verify current state against the diagnosis\n");
        } else {
            sb.append("- action: ").append(proposal.get("action"))
              .append(" target=").append(proposal.get("target"))
              .append(" executed at: ").append(proposal.get("executed_at")).append("\n");
            sb.append("- note: the action itself (e.g. a restart) briefly kills in-flight requests and scrapes; transient errors around execution time are EXPECTED.\n");
        }
        sb.append("\n");

        sb.append("LIVE METRICS EVIDENCE (Prometheus, queried just now):\n");
        for (Map.Entry<String, String> e : metrics.entrySet()) {
            sb.append("- ").append(e.getKey()).append(": ").append(e.getValue()).append("\n");
        }
        return sb.toString();
    }

    private JsonNode parseJson(String text) {
        try {
            int start = text.indexOf('{');
            int end = text.lastIndexOf('}');
            if (start < 0 || end <= start) {
                throw new IllegalStateException("No JSON in model output: " + text);
            }
            return mapper.readTree(text.substring(start, end + 1));
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse verification JSON: " + text, e);
        }
    }

    @PreDestroy
    void shutdown() {
        scheduler.shutdownNow();
    }
}
