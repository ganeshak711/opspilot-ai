package com.opspilot.backend.triage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opspilot.backend.incident.IncidentRepository;
import com.opspilot.backend.llm.GeminiClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class TriageAgent {

    private static final Logger log = LoggerFactory.getLogger(TriageAgent.class);

    private final GeminiClient gemini;
    private final EvidenceGatherer evidence;
    private final IncidentRepository incidents;
    private final ObjectMapper mapper = new ObjectMapper();

    public TriageAgent(GeminiClient gemini, EvidenceGatherer evidence,
                       IncidentRepository incidents) {
        this.gemini = gemini;
        this.evidence = evidence;
        this.incidents = incidents;
    }

    public Map<String, Object> investigate(long incidentId) {
        try {
            // 1. Load the incident and its notification timeline
            Map<String, Object> incident = incidents.findById(incidentId);
            String fingerprint = String.valueOf(incident.get("fingerprint"));
            String application = String.valueOf(incident.get("application"));
            List<Map<String, Object>> events = incidents.eventsForFingerprint(fingerprint);

            // 2. Gather live evidence from Prometheus
            Map<String, String> metrics = evidence.gather(application);

            // 3. Prompt the LLM (5-20s — thinking model)
            String prompt = buildPrompt(incident, events, metrics);
            log.info("[OPSPILOT] TriageAgent investigating incident {} on {} ...", incidentId, application);
            long start = System.currentTimeMillis();
            String raw = gemini.complete(prompt);
            long elapsed = System.currentTimeMillis() - start;

            // 4. Parse and persist the diagnosis
            String json = extractJson(raw);
            JsonNode diagnosis = mapper.readTree(json);

            String severity        = diagnosis.path("severity").asText("UNKNOWN");
            String rootCause       = diagnosis.path("root_cause").asText("UNKNOWN");
            String confidence      = diagnosis.path("confidence").asText("0");
            String evidenceSummary = diagnosis.path("evidence_summary").asText("");
            String actions         = diagnosis.path("recommended_actions").toString();

            incidents.saveTriage(incidentId, severity, rootCause, confidence,
                    evidenceSummary, actions, json, gemini.getModel());

            log.info("[OPSPILOT] Diagnosis {}: {} — {} (confidence={}, {}ms)",
                    incidentId, severity, rootCause, confidence, elapsed);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("incident_id", incidentId);
            result.put("severity", severity);
            result.put("root_cause", rootCause);
            result.put("confidence", confidence);
            result.put("evidence_summary", evidenceSummary);
            result.put("recommended_actions", diagnosis.path("recommended_actions"));
            result.put("missing_information", diagnosis.path("missing_information"));
            result.put("model", gemini.getModel());
            result.put("elapsed_ms", elapsed);
            return result;

        } catch (Exception e) {
            throw new IllegalStateException(
                    "Investigation of incident " + incidentId + " failed: " + e.getMessage(), e);
        }
    }

    private String buildPrompt(Map<String, Object> incident,
                               List<Map<String, Object>> events,
                               Map<String, String> metrics) {
        StringBuilder sb = new StringBuilder();
        sb.append("""
                You are OpsPilot, an autonomous SRE triage agent. Analyze the incident below and diagnose it.

                Respond ONLY with a single JSON object, exactly this shape:
                {"severity": "SEV1 or SEV2 or SEV3", "root_cause": "...", "confidence": 0.0-1.0,
                 "evidence_summary": "...", "recommended_actions": ["..."], "missing_information": ["..."]}

                Rules:
                - SEV1 = service down or unusable, SEV2 = degraded or partial failure, SEV3 = minor.
                - Every claim must be supported by the evidence provided. Never invent metrics.
                - If a metric query returned "no data", that metric does not exist for this service.
                - If evidence is insufficient, set a low confidence and list what is missing.
                - recommended_actions: 1 to 3 concrete next steps for the on-call engineer.

                """);
        sb.append("INCIDENT:\n");
        sb.append("- alertname: ").append(incident.get("alertname")).append("\n");
        sb.append("- application: ").append(incident.get("application")).append("\n");
        sb.append("- alert severity label: ").append(incident.get("severity")).append("\n");
        sb.append("- summary: ").append(incident.get("summary")).append("\n");
        sb.append("- started at: ").append(incident.get("starts_at")).append("\n");
        sb.append("- current status: ").append(incident.get("status")).append("\n\n");

        sb.append("ALERT NOTIFICATION TIMELINE (in order received):\n");
        if (events.isEmpty()) sb.append("- none\n");
        for (Map<String, Object> ev : events) {
            sb.append("- ").append(ev.get("received_at")).append(" : ").append(ev.get("status")).append("\n");
        }
        sb.append("\n");

        sb.append("LIVE METRICS EVIDENCE (Prometheus instant queries run just now):\n");
        for (Map.Entry<String, String> e : metrics.entrySet()) {
            sb.append("- ").append(e.getKey()).append(": ").append(e.getValue()).append("\n");
        }
        return sb.toString();
    }

    private String extractJson(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start >= 0 && end > start) return text.substring(start, end + 1);
        throw new IllegalStateException("No JSON object in model output: " + text);
    }
}
