package com.opspilot.backend.triage;

import com.opspilot.backend.incident.IncidentRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Auto-triggers a TriageAgent investigation when an alert fires. Dedupes
 * Alertmanager's repeat notifications per fingerprint (5-min window) so the
 * LLM runs once per firing cycle, not once per 2-minute repeat.
 */
@Component
public class AutoInvestigator {

    private static final Logger log = LoggerFactory.getLogger(AutoInvestigator.class);

    private final TriageAgent triageAgent;
    private final IncidentRepository incidents;
    private final boolean enabled;

    private final Map<String, Instant> lastRun = new ConcurrentHashMap<>();

    // Single thread: investigations are ~3s each, and serializing them
    // naturally rate-limits LLM calls within Gemini free-tier limits.
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "opspilot-auto-investigator");
        t.setDaemon(true);
        return t;
    });

    public AutoInvestigator(TriageAgent triageAgent,
                            IncidentRepository incidents,
                            @Value("${opspilot.auto-investigate:true}") boolean enabled) {
        this.triageAgent = triageAgent;
        this.incidents = incidents;
        this.enabled = enabled;
    }

    /** Called by the webhook for every alert notification. Never blocks. */
    public void onAlert(String fingerprint, String status) {
        if (!enabled || !"firing".equals(status)) return;

        Instant last = lastRun.get(fingerprint);
        if (last != null && last.isAfter(Instant.now().minus(Duration.ofMinutes(5)))) {
            log.info("[OPSPILOT] Skipping auto-investigation {} — already ran within 5 min", fingerprint);
            return;
        }
        lastRun.put(fingerprint, Instant.now());

        executor.submit(() -> {
            try {
                Long id = incidents.findIdByFingerprint(fingerprint);
                if (id == null) {
                    log.warn("[OPSPILOT] No incident row for {} — skipping", fingerprint);
                    return;
                }
                log.info("[OPSPILOT] AUTO-INVESTIGATION starting: incident {} ({})", id, fingerprint);
                triageAgent.investigate(id);
                log.info("[OPSPILOT] AUTO-INVESTIGATION complete: incident {}", id);
            } catch (Exception e) {
                log.error("[OPSPILOT] AUTO-INVESTIGATION failed for {}: {}", fingerprint, e.getMessage(), e);
            }
        });
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
