package com.opspilot.backend.remediation;

import com.opspilot.backend.incident.IncidentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * The only component allowed to change the system. Enforces the allowlist
 * independently of the RemediationAgent (defense in depth): even if the LLM
 * hallucinated an action, or the proposal row was tampered with, execution
 * is refused here. Every attempt is audited.
 */
@Component
public class Executor {

    private static final Logger log = LoggerFactory.getLogger(Executor.class);

    public static final Set<String> ALLOWED_ACTIONS = Set.of("RESTART_SERVICE", "NO_ACTION");
    public static final Set<String> ALLOWED_TARGETS = Set.of("orders-service", "payments-service");

    private final IncidentRepository incidents;

    public Executor(IncidentRepository incidents) {
        this.incidents = incidents;
    }

    public String execute(String action, String target) {
        if (!ALLOWED_ACTIONS.contains(action)) {
            incidents.audit("executor", "BLOCKED_ACTION",
                    "refused non-allowlisted action '" + action + "'");
            throw new IllegalStateException("Action not allowlisted: " + action);
        }
        if ("NO_ACTION".equals(action)) {
            incidents.audit("executor", "NO_ACTION", "nothing to execute");
            return "No execution required";
        }
        if (!ALLOWED_TARGETS.contains(target)) {
            incidents.audit("executor", "BLOCKED_TARGET",
                    "refused non-allowlisted target '" + target + "'");
            throw new IllegalStateException("Target not allowlisted: " + target);
        }

        incidents.audit("executor", "EXECUTE_ATTEMPT", "docker restart " + target);
        log.info("[OPSPILOT] EXECUTOR: docker restart {}", target);
        try {
            Process p = new ProcessBuilder("docker", "restart", target)
                    .redirectErrorStream(true).start();
            boolean finished = p.waitFor(90, TimeUnit.SECONDS);
            String output = new String(p.getInputStream().readAllBytes()).trim();
            if (!finished) {
                p.destroyForcibly();
                throw new IllegalStateException("docker restart timed out after 90s");
            }
            if (p.exitValue() != 0) {
                throw new IllegalStateException("docker restart failed: " + output);
            }
            incidents.audit("executor", "EXECUTED",
                    "docker restart " + target + " -> " + output);
            log.info("[OPSPILOT] EXECUTOR: success — {}", output);
            return output;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            incidents.audit("executor", "EXECUTION_FAILED", "interrupted");
            throw new IllegalStateException("Execution interrupted", e);
        } catch (Exception e) {
            incidents.audit("executor", "EXECUTION_FAILED",
                    "docker restart " + target + ": " + e.getMessage());
            throw new IllegalStateException("Execution failed: " + e.getMessage(), e);
        }
    }
}
