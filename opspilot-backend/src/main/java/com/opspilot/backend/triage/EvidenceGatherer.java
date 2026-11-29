package com.opspilot.backend.triage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class EvidenceGatherer {

    private final RestClient prometheus;
    private final ObjectMapper mapper = new ObjectMapper();

    public EvidenceGatherer(RestClient.Builder builder,
                            @Value("${opspilot.prometheus-url}") String prometheusUrl) {
        this.prometheus = builder.baseUrl(prometheusUrl).build();
    }

    public Map<String, String> gather(String application) {
        Map<String, String> results = new LinkedHashMap<>();
        String[][] queries = {
            {"service_up",                "up{job=\"" + application + "\"}"},
            {"error_rate_5m_per_sec",     "sum(rate(http_server_requests_seconds_count{application=\"" + application + "\",status=~\"5..\"}[5m]))"},
            {"request_rate_5m_per_sec",   "sum(rate(http_server_requests_seconds_count{application=\"" + application + "\"}[5m]))"},
            {"db_pool_active",            "hikaricp_connections_active{application=\"" + application + "\"}"},
            {"db_pool_max",               "hikaricp_connections_max{application=\"" + application + "\"}"},
            {"db_pool_pending",           "hikaricp_connections_pending{application=\"" + application + "\"}"},
            {"db_pool_timeouts_total",    "hikaricp_connections_timeout_total{application=\"" + application + "\"}"},
            {"jvm_heap_used_bytes",       "sum(jvm_memory_used_bytes{application=\"" + application + "\",area=\"heap\"})"},
        };
        for (String[] q : queries) {
            results.put(q[0], query(q[1]));
        }
        return results;
    }

    private String query(String promql) {
        try {
            // BUG FIX: Spring's UriBuilder treats '{...}' in values as URI
            // template variables ("Map has no value for 'job'"). Pre-encoding
            // the PromQL removes all braces before Spring ever sees them.
            String encoded = URLEncoder.encode(promql, StandardCharsets.UTF_8);
            String body = prometheus.get()
                    .uri("/api/v1/query?query=" + encoded)
                    .retrieve().body(String.class);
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
