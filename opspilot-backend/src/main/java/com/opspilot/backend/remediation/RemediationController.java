package com.opspilot.backend.remediation;

import com.opspilot.backend.incident.IncidentRepository;
import com.opspilot.backend.verification.VerificationAgent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class RemediationController {

    private static final Logger log = LoggerFactory.getLogger(RemediationController.class);

    private final RemediationAgent remediationAgent;
    private final Executor executor;
    private final VerificationAgent verificationAgent;
    private final IncidentRepository incidents;
    private final String approverToken;

    public RemediationController(RemediationAgent remediationAgent, Executor executor,
                                 VerificationAgent verificationAgent, IncidentRepository incidents,
                                 @Value("${opspilot.approver-token}") String approverToken) {
        this.remediationAgent = remediationAgent;
        this.executor = executor;
        this.verificationAgent = verificationAgent;
        this.incidents = incidents;
        this.approverToken = approverToken;
    }

    @PostMapping("/incidents/{id}/remediation/propose")
    public Map<String, Object> propose(@PathVariable long id) {
        return remediationAgent.propose(id);
    }

    @GetMapping("/remediation/pending")
    public List<Map<String, Object>> pending() {
        return incidents.pendingProposals();
    }

    /** THE GATE: human approval with token. Only then does the executor run. */
    @PostMapping("/remediation/{id}/approve")
    public Map<String, Object> approve(@PathVariable long id,
                                       @RequestHeader(value = "X-Approver", defaultValue = "unknown") String approver,
                                       @RequestHeader(value = "X-Approver-Token", defaultValue = "") String token) {
        requireApprover(approver, token);

        Map<String, Object> proposal = incidents.proposalById(id);
        if (!"PENDING".equals(proposal.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Proposal is " + proposal.get("status") + ", not PENDING");
        }

        incidents.decideProposal(id, "APPROVED", approver);
        incidents.audit("human:" + approver, "APPROVED",
                "proposal " + id + ": " + proposal.get("action") + " target=" + proposal.get("target"));
        log.info("[OPSPILOT] Proposal #{} APPROVED by {}", id, approver);

        String result;
        try {
            result = executor.execute((String) proposal.get("action"),
                                      (String) proposal.get("target"));
        } catch (Exception e) {
            incidents.markExecuted(id, "FAILED", e.getMessage());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Execution failed: " + e.getMessage());
        }
        incidents.markExecuted(id, "EXECUTED", result);

        // Phase 4b: close the loop — verify recovery after the blip clears
        long incidentId = ((Number) proposal.get("incident_id")).longValue();
        boolean verificationScheduled = false;
        if ("RESTART_SERVICE".equals(proposal.get("action"))) {
            verificationAgent.scheduleVerification(incidentId, id, 90);
            verificationScheduled = true;
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("proposal_id", id);
        response.put("status", "EXECUTED");
        response.put("result", result);
        response.put("verification_scheduled", verificationScheduled);
        return response;
    }

    @PostMapping("/remediation/{id}/reject")
    public Map<String, Object> reject(@PathVariable long id,
                                      @RequestHeader(value = "X-Approver", defaultValue = "unknown") String approver,
                                      @RequestHeader(value = "X-Approver-Token", defaultValue = "") String token) {
        requireApprover(approver, token);
        incidents.decideProposal(id, "REJECTED", approver);
        incidents.audit("human:" + approver, "REJECTED", "proposal " + id);
        return Map.of("proposal_id", id, "status", "REJECTED");
    }

    @GetMapping("/audit")
    public List<Map<String, Object>> audit(@RequestParam(defaultValue = "50") int limit) {
        return incidents.recentAudit(limit);
    }

    private void requireApprover(String approver, String token) {
        if (approverToken == null || approverToken.isBlank() || !approverToken.equals(token)) {
            incidents.audit("human:" + approver, "AUTH_FAILED", "invalid or missing approver token");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid approver token");
        }
    }
}
