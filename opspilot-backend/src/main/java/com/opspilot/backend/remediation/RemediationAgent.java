package com.opspilot.backend.remediation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opspilot.backend.incident.IncidentRepository;
import com.opspilot.backend.llm.GeminiClient;
import com.opspilot.backend.triage.EvidenceGatherer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Proposes ONE remediation action per incident, chosen from a hardcoded
 * allowlist. The LLM never defines what is allowed — we do. It only picks.
 * Proposing is safe: nothing executes without human approval.
 */
@Component
public class RemediationAgent {

    private static final Logger log = LoggerFactory.getLogger(RemediationAgent.class);

    public static final Set<String> ALLOWED_ACTIONS = Set.of("RESTART_SERVICE", "NO_ACTION");
    public static final Set<String> ALLOWED_TARGETS = Set.of("orders-service", "payments-service");

    private final GeminiClient gemini;
    private final EvidenceGatherer evidence;
    private final IncidentRepository incidents;
    private final ObjectMapper mapper = new ObjectMapper();

    public RemediationAgent(GeminiClient gemini, EvidenceGatherer evidence,
                            IncidentRepository incidents) {
        this.gemini = gemini;
        this.evidence = evidence;
        this.incidents = incidents;
    }

    public Map<String, Object> propose(long incidentId) {
        Map<String, Object> incident = incidents.findById(incidentId);
        Map<String, Object> diagnosis = incidents.latestTriageFor(incidentId);
        if (diagnosis == null) {
            throw new IllegalStateException(
                    "No diagnosis exists for incident " + incidentId + " — investigate first");
        }
        if (incidents.hasPendingProposal(incidentId)) {
            log.info("[OPSPILOT] Remediation skipped for incident {} — proposal already pending", incidentId);
            return Map.of("skipped", true, "reason", "pending proposal exists");
        }

        String application = String.valueOf(incident.get("application"));
        Map<String, String> metrics = evidence.gather(application);

        String prompt = buildPrompt(incident, diagnosis, metrics);
        log.info("[OPSPILOT] RemediationAgent proposing for incident {} ...", incidentId);
        String raw = gemini.complete(prompt);
        JsonNode node = parseJson(raw);

        String action        = node.path("action").asText("NO_ACTION");
        String target        = node.path("target").asText("");
        String justification = node.path("justification").asText("");
        String risk          = node.path("risk_level").asText("medium");

        if (!ALLOWED_ACTIONS.contains(action)) {
            incidents.audit("AI:remediation", "BLOCKED_INVALID_ACTION",
                    "LLM proposed '" + action + "' which is not in the allowlist " + ALLOWED_ACTIONS);
            throw new IllegalStateException("LLM proposed non-allowlisted action: " + action);
        }
        if ("RESTART_SERVICE".equals(action) && !ALLOWED_TARGETS.contains(target)) {
            incidents.audit("AI:remediation", "BLOCKED_INVALID_TARGET",
                    "LLM proposed target '" + target + "' which is not allowlisted");
            throw new IllegalStateException("LLM proposed non-allowlisted target: " + target);
        }

        long proposalId = incidents.saveProposal(incidentId, action, target, justification, risk);
        incidents.audit("AI:remediation", "PROPOSAL_CREATED",
                "incident " + incidentId + ": " + action + " target=" + target + " risk=" + risk);

        log.info("[OPSPILOT] REMEDIATION PROPOSAL #{}: {} {} (risk={}) — awaiting human approval",
                proposalId, action, target, risk);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("proposal_id", proposalId);
        result.put("incident_id", incidentId);
        result.put("action", action);
        result.put("target", target);
        result.put("justification", justification);
        result.put("risk_level", risk);
        result.put("status", "PENDING");
        return result;
    }

    private String buildPrompt(Map<String, Object> incident,
                               Map<String, Object> diagnosis,
                               Map<String, String> metrics) {
        StringBuilder sb = new StringBuilder();
        sb.append("""
                You are OpsPilot's remediation advisor. Based on the incident, the AI diagnosis, and live metrics, propose exactly ONE remediation action.

                ALLOWLIST — you MUST choose exactly one of these:
                - RESTART_SERVICE: restart the affected service's container. Appropriate when the service is wedged, resource-exhausted, or its in-memory state is corrupted and a restart clears it. Set target to the container name.
                - NO_ACTION: no safe automated action applies. Set target to an empty string.

                Respond ONLY as JSON:
                {"action": "RESTART_SERVICE or NO_ACTION", "target": "container name or empty string", "justification": "...", "risk_level": "low or medium or high"}

                Rules:
                - Judge the CURRENT state, not the incident's history. If the alert is firing NOW and the service is degraded NOW, propose the allowlisted action that restores service NOW — even if the problem may recur and needs a permanent engineering fix later. A temporary restore is still worth proposing; mention the permanent fix inside the justification.
                - Choose NO_ACTION only when the service currently looks healthy, or when no allowlisted action could plausibly help.
                - justification must cite specific live metric values.
                - risk_level: low = routine and reversible; medium = brief downtime possible; high = could worsen the incident.

                """);
        sb.append("INCIDENT:\n");
        sb.append("- alertname: ").append(incident.get("alertname")).append("\n");
        sb.append("- application: ").append(incident.get("application")).append("\n");
        sb.append("- status: ").append(incident.get("status")).append("\n\n");
        sb.append("AI DIAGNOSIS:\n");
        sb.append("- severity: ").append(diagnosis.get("severity")).append("\n");
        sb.append("- root cause: ").append(diagnosis.get("root_cause")).append("\n");
        sb.append("- confidence: ").append(diagnosis.get("confidence")).append("\n");
        sb.append("- evidence: ").append(diagnosis.get("evidence")).append("\n\n");
        sb.append("LIVE METRICS (Prometheus, queried just now):\n");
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
            throw new IllegalStateException("Failed to parse remediation JSON: " + text, e);
        }
    }
}
