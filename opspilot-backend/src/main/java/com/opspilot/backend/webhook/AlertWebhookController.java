package com.opspilot.backend.webhook;

import com.opspilot.backend.incident.IncidentRepository;
import com.opspilot.backend.triage.AutoInvestigator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class AlertWebhookController {

    private static final Logger log = LoggerFactory.getLogger(AlertWebhookController.class);

    private final IncidentRepository incidents;
    private final AutoInvestigator autoInvestigator;

    public AlertWebhookController(IncidentRepository incidents, AutoInvestigator autoInvestigator) {
        this.incidents = incidents;
        this.autoInvestigator = autoInvestigator;
    }

    @PostMapping("/alerts")
    public ResponseEntity<Map<String, Object>> receive(@RequestBody AlertPayload payload) {
        int stored = 0;
        for (AlertPayload.Alert alert : payload.alerts()) {
            String alertname   = alert.labels().getOrDefault("alertname", "unknown");
            String application = alert.labels().getOrDefault("application", "unknown");
            String severity    = alert.labels().getOrDefault("severity", "unknown");
            String summary     = alert.annotations().getOrDefault("summary", "");

            incidents.upsert(alert.fingerprint(), alertname, application,
                    severity, alert.status(), summary, alert.startsAt(), alert.endsAt());
            incidents.recordEvent(alert.fingerprint(), alertname, alert.status());

            log.info("[OPSPILOT] {} {} on {} (severity={})",
                    alert.status().toUpperCase(), alertname, application, severity);

            // Phase 3b: fire-and-forget AI investigation on firing alerts
            autoInvestigator.onAlert(alert.fingerprint(), alert.status());
            stored++;
        }
        return ResponseEntity.ok(Map.of("received", stored));
    }

    @GetMapping("/incidents")
    public List<Map<String, Object>> incidents(@RequestParam(defaultValue = "20") int limit) {
        return incidents.recent(limit);
    }

    @GetMapping("/alert-events")
    public List<Map<String, Object>> alertEvents(@RequestParam(defaultValue = "50") int limit) {
        return incidents.recentEvents(limit);
    }
}
