package com.opspilot.backend.postmortem;

import com.opspilot.backend.incident.IncidentRepository;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/incidents")
public class PostmortemController {

    private final PostmortemAgent postmortemAgent;
    private final IncidentRepository incidents;

    public PostmortemController(PostmortemAgent postmortemAgent, IncidentRepository incidents) {
        this.postmortemAgent = postmortemAgent;
        this.incidents = incidents;
    }

    /** Generate (or regenerate) the postmortem for an incident. */
    @PostMapping("/{id}/postmortem")
    public Map<String, Object> generate(@PathVariable long id) {
        return postmortemAgent.generate(id);
    }

    /** Stored postmortems, newest first. */
    @GetMapping("/{id}/postmortem")
    public List<Map<String, Object>> postmortems(@PathVariable long id) {
        return incidents.postmortemsFor(id);
    }
}
