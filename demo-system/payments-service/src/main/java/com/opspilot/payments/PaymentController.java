package com.opspilot.payments;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
public class PaymentController {

    private final StringRedisTemplate redis;

    public PaymentController(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @PostMapping("/payment")
    public Map<String, Object> pay(@RequestBody Map<String, Object> body) {
        String orderId = String.valueOf(body.get("orderId"));
        redis.opsForValue().set("payment:" + orderId, "PAID");
        return Map.of("orderId", orderId, "status", "PAID");
    }

    @GetMapping("/payments/{orderId}")
    public Map<String, Object> status(@PathVariable String orderId) {
        return Map.of("orderId", orderId,
                      "status", redis.opsForValue().get("payment:" + orderId));
    }
}
