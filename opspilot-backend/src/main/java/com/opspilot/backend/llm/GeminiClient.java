package com.opspilot.backend.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/**
 * Minimal client for the Gemini generateContent API — the exact contract we
 * verified with curl: POST {base}/models/{model}:generateContent with an
 * x-goog-api-key header. No SDK, no extra dependency.
 */
@Component
public class GeminiClient {

    private final RestClient rest;
    private final String model;
    private final String apiKey;
    private final ObjectMapper mapper = new ObjectMapper();

    public GeminiClient(RestClient.Builder builder,
                        @Value("${opspilot.llm.base-url}") String baseUrl,
                        @Value("${opspilot.llm.model}") String model,
                        @Value("${opspilot.llm.api-key}") String apiKey) {
        this.rest = builder.baseUrl(baseUrl).build();
        this.model = model;
        this.apiKey = apiKey;
    }

    public String getModel() {
        return model;
    }

    /** Sends one prompt, returns the model's final answer text (thinking parts excluded). */
    public String complete(String prompt) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException(
                "GEMINI_API_KEY is not set. Check .env and the docker-compose environment block.");
        }

        Map<String, Object> body = Map.of(
            "contents", List.of(Map.of("parts", List.of(Map.of("text", prompt)))),
            "generationConfig", Map.of(
                "responseMimeType", "application/json",
                "maxOutputTokens", 2048)
        );

        String response = rest.post()
                .uri("/models/{model}:generateContent", model)
                .header("x-goog-api-key", apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(s -> s.is4xxClientError() || s.is5xxServerError(),
                        (req, res) -> {
                            String err = new String(res.getBody().readAllBytes());
                            throw new IllegalStateException(
                                "Gemini API error " + res.getStatusCode() + ": " + err);
                        })
                .body(String.class);

        return extractText(response);
    }

    /** Joins all non-thought text parts from the first candidate. */
    private String extractText(String response) {
        try {
            JsonNode parts = mapper.readTree(response)
                    .path("candidates").path(0).path("content").path("parts");
            StringBuilder sb = new StringBuilder();
            for (JsonNode part : parts) {
                if (part.hasNonNull("text") && !part.path("thought").asBoolean(false)) {
                    sb.append(part.get("text").asText());
                }
            }
            if (sb.isEmpty()) {
                throw new IllegalStateException("Empty response from Gemini: " + response);
            }
            return sb.toString();
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse Gemini response: " + response, e);
        }
    }
}
