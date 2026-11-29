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
 * Fixed battery of Prometheus instant queries. Includes BOTH 1m and 5m rate
 * windows (verifier needs current-state vs smeared-history), ecosystem
 * liveness for both services, and timeouts as BOTH a cumulative total and a
 * 5m increase — a high total with a zero increase means past trouble, not a
 * current problem.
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
            {"service_up",               "up{job=\"" + application + "\"}"},
            {"error_rate_1m_per_sec",   "sum(rate(http_server_requests_seconds_count{application=\"" + application + "\",status=~\"5..\"}[1m]))"},
            {"request_rate_1m_per_sec", "sum(rate(http_server_requests_seconds_count{application=\"" + application + "\"}[1m]))"},
            {"error_rate_5m_per_sec",   "sum(rate(http_server_requests_seconds_count{application=\"" + application + "\",status=~\"5..\"}[5m]))"},
            {"request_rate_5m_per_sec", "sum(rate(http_server_requests_seconds_count{application=\"" + application + "\"}[5m]))"},
            {"db_pool_active",          "hikaricp_connections_active{application=\"" + application + "\"}"},
            {"db_pool_max",             "hikaricp_connections_max{application=\"" + application + "\"}"},
            {"db_pool_pending",         "hikaricp_connections_pending{application=\"" + application + "\"}"},
            {"db_pool_timeouts_total",  "hikaricp_connections_timeout_total{application=\"" + application + "\"}"},
            {"db_pool_timeouts_increase_5m", "sum(increase(hikaricp_connections_timeout_total{application=\"" + application + "\"}[5m]))"},
            {"jvm_heap_used_bytes",     "sum(jvm_memory_used_bytes{application=\"" + application + "\",area=\"heap\"})"},
            // Ecosystem liveness — lets the AI see downstream outages
            {"orders_up",               "up{job=\"orders-service\"}"},
            {"payments_up",             "up{job=\"payments-service\"}"},
        };
        for (String[] q : queries) {
            results.put(q[0], query(q[1]));
        }
        return results;
    }

    private String query(String promql) {
        try {
            // Pass a pre-built java.net.URI: uri(String) re-encodes percent
            // escapes (%7B -> %257B) which Prometheus rejects with 400.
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
