package com.opspilot.backend.incident;

import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/incidents")
public class IncidentDetailController {

    private final IncidentRepository incidents;

    public IncidentDetailController(IncidentRepository incidents) {
        this.incidents = incidents;
    }

    @GetMapping("/{id}/triage")
    public List<Map<String, Object>> triage(@PathVariable long id) {
        return incidents.triageFor(id);
    }

    @GetMapping("/{id}/proposals")
    public List<Map<String, Object>> proposals(@PathVariable long id) {
        return incidents.proposalsForIncident(id);
    }
}
