package com.opspilot.backend.triage;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api")
public class TriageController {

    private final TriageAgent triageAgent;

    public TriageController(TriageAgent triageAgent) {
        this.triageAgent = triageAgent;
    }

    @PostMapping("/incidents/{id}/investigate")
    public Map<String, Object> investigate(@PathVariable long id) {
        return triageAgent.investigate(id);
    }
}
