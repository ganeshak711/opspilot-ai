package com.opspilot.orders;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.Map;

@RestController
public class OrderController {

    private final JdbcTemplate jdbc;
    private final RestClient payments;

    // Chaos hook: when true, every order holds a DB connection for 3s
    private volatile boolean slowMode = false;

    public OrderController(JdbcTemplate jdbc, RestClient.Builder builder,
                           org.springframework.core.env.Environment env) {
        this.jdbc = jdbc;
        this.payments = builder
                .baseUrl(env.getProperty("payments.base-url", "http://payments-service:8081"))
                .build();
    }

    @PostMapping("/orders")
    public ResponseEntity<Map<String, Object>> createOrder(@RequestBody Map<String, Object> body) {
        String item = String.valueOf(body.getOrDefault("item", "unknown"));
        BigDecimal amount = new BigDecimal(String.valueOf(body.getOrDefault("amount", "0")));

        if (slowMode) {
            // Simulates a slow query: connection is held for 3 seconds
            jdbc.execute("SELECT pg_sleep(3)");
        }

        Long id = jdbc.queryForObject(
                "INSERT INTO orders (item, amount) VALUES (?, ?) RETURNING id",
                Long.class, item, amount);

        try {
            payments.post().uri("/payment")
                    .body(Map.of("orderId", id, "amount", amount))
                    .retrieve().toEntity(String.class);
        } catch (Exception e) {
            jdbc.update("UPDATE orders SET status = 'PAYMENT_FAILED' WHERE id = ?", id);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("orderId", id, "status", "PAYMENT_FAILED",
                                 "error", e.getMessage()));
        }

        jdbc.update("UPDATE orders SET status = 'PAID' WHERE id = ?", id);
        return ResponseEntity.ok(Map.of("orderId", id, "status", "PAID"));
    }

    // Chaos control endpoints — your chaos scripts call these
    @PostMapping("/admin/slow-mode")
    public Map<String, Object> setSlowMode(@RequestBody Map<String, Object> body) {
        this.slowMode = Boolean.TRUE.equals(body.get("enabled"));
        return Map.of("slowMode", this.slowMode);
    }

    @GetMapping("/healthz")
    public Map<String, Object> health() {
        return Map.of("status", "UP", "slowMode", slowMode);
    }
}
