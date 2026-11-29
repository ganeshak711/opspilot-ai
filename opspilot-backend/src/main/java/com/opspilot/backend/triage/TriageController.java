package com.opspilot.backend.triage;

import com.opspilot.backend.incident.IncidentRepository;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/incidents")
public class TriageController {

    private final TriageAgent triageAgent;
    private final IncidentRepository incidents;

    public TriageController(TriageAgent triageAgent, IncidentRepository incidents) {
        this.triageAgent = triageAgent;
        this.incidents = incidents;
    }

    /** Trigger an AI investigation of an incident. Takes 5-20s. */
    @PostMapping("/{id}/investigate")
    public Map<String, Object> investigate(@PathVariable long id) {
        return triageAgent.investigate(id);
    }

    /** Stored diagnoses for an incident. */
    @GetMapping("/{id}/diagnosis")
    public List<Map<String, Object>> diagnosis(@PathVariable long id) {
        return incidents.triageFor(id);
    }
}
