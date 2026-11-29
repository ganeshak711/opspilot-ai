package com.opspilot.backend.triage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Runs a fixed battery of Prometheus instant queries for the affected
 * application and returns human-readable results the LLM can reason over.
 */
@Component
public class EvidenceGatherer {

    private final RestClient rest;
    private final String prometheusUrl;
    private final ObjectMapper mapper = new ObjectMapper();

    public EvidenceGatherer(RestClient.Builder builder,
                            @Value("${opspilot.prometheus-url}") String prometheusUrl) {
        this.rest = builder.build();
        this.prometheusUrl = prometheusUrl;
    }

    public Map<String, String> gather(String application) {
        Map<String, String> results = new LinkedHashMap<>();
        String[][] queries = {
            {"service_up",                "up{job=\"" + application + "\"}"},
            {"error_rate_5m_per_sec",    "sum(rate(http_server_requests_seconds_count{application=\"" + application + "\",status=~\"5..\"}[5m]))"},
            {"request_rate_5m_per_sec",  "sum(rate(http_server_requests_seconds_count{application=\"" + application + "\"}[5m]))"},
            {"db_pool_active",           "hikaricp_connections_active{application=\"" + application + "\"}"},
            {"db_pool_max",              "hikaricp_connections_max{application=\"" + application + "\"}"},
            {"db_pool_pending",          "hikaricp_connections_pending{application=\"" + application + "\"}"},
            {"db_pool_timeouts_total",   "hikaricp_connections_timeout_total{application=\"" + application + "\"}"},
            {"jvm_heap_used_bytes",      "sum(jvm_memory_used_bytes{application=\"" + application + "\",area=\"heap\"})"},
        };
        for (String[] q : queries) {
            results.put(q[0], query(q[1]));
        }
        return results;
    }

    private String query(String promql) {
        try {
            // Spring's uri(String) treats input as a URI TEMPLATE and re-encodes
            // existing percent escapes (%7B -> %257B), so Prometheus receives
            // literal %7B in the PromQL -> 400 parse errors. Passing a
            // pre-built java.net.URI bypasses template processing entirely.
            URI uri = URI.create(prometheusUrl + "/api/v1/query?query="
                    + URLEncoder.encode(promql, StandardCharsets.UTF_8));
            String body = rest.get().uri(uri).retrieve().body(String.class);
            JsonNode result = mapper.readTree(body).path("data").path("result");
            if (!result.isArray() || result.isEmpty()) return "no data";
            StringBuilder sb = new StringBuilder();
            for (JsonNode series : result) {
                if (sb.length() > 0) sb.append("; ");
                sb.append(series.path("value").path(1).asText());
            }
            return sb.toString();
        } catch (Exception e) {
            return "query failed: " + e.getMessage();
        }
    }
}
