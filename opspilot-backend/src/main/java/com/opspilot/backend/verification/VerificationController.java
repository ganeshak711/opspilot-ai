package com.opspilot.backend.verification;

import com.opspilot.backend.incident.IncidentRepository;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class VerificationController {

    private final VerificationAgent verificationAgent;
    private final IncidentRepository incidents;

    public VerificationController(VerificationAgent verificationAgent,
                                  IncidentRepository incidents) {
        this.verificationAgent = verificationAgent;
        this.incidents = incidents;
    }

    /** Manual immediate verification of an incident's current state. */
    @PostMapping("/incidents/{id}/verify")
    public Map<String, Object> verify(@PathVariable long id) {
        return verificationAgent.verify(id, null);
    }

    @GetMapping("/incidents/{id}/verifications")
    public List<Map<String, Object>> verifications(@PathVariable long id) {
        return incidents.verificationsFor(id);
    }
}
