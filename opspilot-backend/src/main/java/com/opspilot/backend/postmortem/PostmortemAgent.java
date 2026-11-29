package com.opspilot.backend.postmortem;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opspilot.backend.incident.IncidentRepository;
import com.opspilot.backend.llm.GeminiClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes the SRE postmortem after an incident recovers. Consumes the full
 * incident bundle: alert notifications, every AI diagnosis, every proposal
 * with its human decision, and every verification. Also reviews how well
 * OpsPilot itself handled the incident — the self-evaluation angle.
 */
@Component
public class PostmortemAgent {

    private static final Logger log = LoggerFactory.getLogger(PostmortemAgent.class);

    private final GeminiClient gemini;
    private final IncidentRepository incidents;
    private final ObjectMapper mapper = new ObjectMapper();

    public PostmortemAgent(GeminiClient gemini, IncidentRepository incidents) {
        this.gemini = gemini;
        this.incidents = incidents;
    }

    public Map<String, Object> generate(long incidentId) {
        // 1. Load the full bundle
        Map<String, Object> incident = incidents.findById(incidentId);
        String fingerprint = String.valueOf(incident.get("fingerprint"));
        List<Map<String, Object>> events = incidents.eventsForFingerprint(fingerprint);
        List<Map<String, Object>> triage = incidents.triageFor(incidentId);
        List<Map<String, Object>> proposals = incidents.proposalsForIncident(incidentId);
        List<Map<String, Object>> verifications = incidents.verificationsFor(incidentId);

        // 2. Prompt + LLM
        String prompt = buildPrompt(incident, events, triage, proposals, verifications);
        log.info("[OPSPILOT] PostmortemAgent writing report for incident {} ...", incidentId);
        long start = System.currentTimeMillis();
        String raw = gemini.complete(prompt);
        long elapsed = System.currentTimeMillis() - start;

        // 3. Parse + persist
        JsonNode node = parseJson(raw);
        String title        = node.path("title").asText("Untitled incident");
        String severity     = node.path("severity").asText("UNKNOWN");
        String impact       = node.path("impact").asText("");
        String rootCause    = node.path("root_cause").asText("");
        String resolution   = node.path("resolution").asText("");
        String timeline     = node.path("timeline").toString();
        String whatWorked   = node.path("what_worked_well").toString();
        String improvements = node.path("what_could_improve").toString();
        String prevention   = node.path("prevention_actions").toString();

        incidents.savePostmortem(incidentId, title, severity, impact, rootCause, resolution,
                timeline, whatWorked, improvements, prevention, raw, gemini.getModel());
        incidents.audit("AI:postmortem", "POSTMORTEM_CREATED",
                "incident " + incidentId + ": " + title);
        log.info("[OPSPILOT] POSTMORTEM created for incident {}: \"{}\" ({}ms)",
                incidentId, title, elapsed);

        // 4. Response with parsed arrays
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("incident_id", incidentId);
        result.put("title", title);
        result.put("severity", severity);
        result.put("impact", impact);
        result.put("root_cause", rootCause);
        result.put("resolution", resolution);
        result.put("timeline", node.path("timeline"));
        result.put("what_worked_well", node.path("what_worked_well"));
        result.put("what_could_improve", node.path("what_could_improve"));
        result.put("prevention_actions", node.path("prevention_actions"));
        result.put("elapsed_ms", elapsed);
        return result;
    }

    private String buildPrompt(Map<String, Object> incident,
                               List<Map<String, Object>> events,
                               List<Map<String, Object>> triage,
                               List<Map<String, Object>> proposals,
                               List<Map<String, Object>> verifications) {
        StringBuilder sb = new StringBuilder();
        sb.append("""
                You are OpsPilot's postmortem agent. Write a blameless SRE postmortem for the incident below, using ONLY the provided records. Never invent events.

                Respond ONLY as JSON:
                {"title": "...", "severity": "SEV1 or SEV2 or SEV3", "impact": "...",
                 "root_cause": "...", "resolution": "...",
                 "timeline": [{"time": "...", "event": "..."}],
                 "what_worked_well": ["..."], "what_could_improve": ["..."],
                 "prevention_actions": ["..."]}

                Rules:
                - timeline: chronological, derived from the records. Attribute each step to its actor (monitoring, AI triage, human, executor, verifier).
                - root_cause: the technical cause, distinct from the alert symptom.
                - resolution: what actually fixed it, including who approved the action.
                - what_worked_well / what_could_improve: evaluate BOTH the application's behavior AND how the OpsPilot AI system handled the incident (detection speed, diagnosis quality, the approval gate, any spurious alerts during recovery).
                - prevention_actions: 2-4 concrete engineering actions.
                - Note: the alert may have fired in multiple separate cycles over time. If so, focus on the most recent cycle and briefly note earlier ones.

                """);

        sb.append("INCIDENT:\n");
        sb.append("- id: ").append(incident.get("id")).append("\n");
        sb.append("- alertname: ").append(incident.get("alertname")).append("\n");
        sb.append("- application: ").append(incident.get("application")).append("\n");
        sb.append("- alert severity label: ").append(incident.get("severity")).append("\n");
        sb.append("- summary: ").append(incident.get("summary")).append("\n");
        sb.append("- alert started: ").append(incident.get("starts_at")).append("\n");
        sb.append("- current status: ").append(incident.get("status")).append("\n\n");

        sb.append("ALERT NOTIFICATION TIMELINE (all webhook notifications, in order):\n");
        if (events.isEmpty()) sb.append("- none\n");
        for (Map<String, Object> ev : events) {
            sb.append("- [").append(ev.get("received_at")).append("] ")
              .append(ev.get("status")).append("\n");
        }
        sb.append("\n");

        sb.append("AI TRIAGE REPORTS (oldest first):\n");
        if (triage.isEmpty()) sb.append("- none\n");
        List<Map<String, Object>> triageAsc = new ArrayList<>(triage);
        java.util.Collections.reverse(triageAsc);
        for (Map<String, Object> t : triageAsc) {
            sb.append("- [").append(t.get("created_at")).append("] severity=")
              .append(t.get("severity")).append(" confidence=").append(t.get("confidence"))
              .append(" root_cause=").append(t.get("root_cause")).append("\n");
        }
        sb.append("\n");

        sb.append("REMEDIATION PROPOSALS AND HUMAN DECISIONS (oldest first):\n");
        if (proposals.isEmpty()) sb.append("- none\n");
        for (Map<String, Object> p : proposals) {
            sb.append("- [").append(p.get("proposed_at")).append("] AI proposed ")
              .append(p.get("action")).append(" target=").append(p.get("target"))
              .append(" risk=").append(p.get("risk_level")).append("\n");
            if (p.get("decided_at") != null) {
                sb.append("  [").append(p.get("decided_at")).append("] human ")
                  .append(p.get("decided_by")).append(" -> ").append(p.get("status")).append("\n");
            }
            if (p.get("executed_at") != null) {
                sb.append("  [").append(p.get("executed_at")).append("] executor result: ")
                  .append(p.get("execution_result")).append("\n");
            }
        }
        sb.append("\n");

        sb.append("VERIFICATION REPORTS (newest first):\n");
        if (verifications.isEmpty()) sb.append("- none\n");
        for (Map<String, Object> v : verifications) {
            sb.append("- [").append(v.get("created_at")).append("] outcome=")
              .append(v.get("outcome")).append(" — ").append(v.get("evidence")).append("\n");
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
            throw new IllegalStateException("Failed to parse postmortem JSON: " + text, e);
        }
    }
}
