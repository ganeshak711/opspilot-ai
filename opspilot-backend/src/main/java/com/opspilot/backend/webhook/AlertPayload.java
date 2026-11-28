package com.opspilot.backend.webhook;

import java.util.List;
import java.util.Map;

/**
 * Maps Alertmanager's webhook JSON (docs: prometheus.io/docs/alerting/latest
 * /notifications). Unknown fields in the JSON are ignored by Spring's Jackson
 * config, so this record only declares what we use.
 */
public record AlertPayload(
        String version,
        String status,                 // group-level: firing | resolved
        String receiver,
        Map<String, String> groupLabels,
        Map<String, String> commonLabels,
        Map<String, String> commonAnnotations,
        List<Alert> alerts
) {
    public record Alert(
            String status,             // per-alert: firing | resolved
            Map<String, String> labels,
            Map<String, String> annotations,
            String startsAt,
            String endsAt,
            String generatorURL,
            String fingerprint         // stable ID per alert instance — our dedupe key
    ) {}
}
