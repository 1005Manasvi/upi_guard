package com.upiguard.payment.review;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.upiguard.payment.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Calls the fraud service's slow, offline endpoints (ring search, LLM report). Kept apart from FraudClient,
 * whose 800 ms timeout is right for scoring a live payment but far too short for writing a report.
 */
@Component
public class CaseIntelClient {

    public record ReportResult(String report, @JsonProperty("generated_by") String generatedBy) {
    }

    private final RestClient http;

    public CaseIntelClient(RestClient.Builder builder,
                           @Value("${app.fraud.url}") String baseUrl,
                           @Value("${app.fraud.intel-timeout-ms:90000}") long timeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofMillis(timeoutMs));
        this.http = builder.baseUrl(baseUrl).requestFactory(factory).build();
    }

    public JsonNode findRings(List<RingEdge> edges) {
        return call(() -> http.post().uri("/rings").body(Map.of("edges", edges)).retrieve().body(JsonNode.class));
    }

    public ReportResult writeReport(ReviewCase.Kind kind, Map<String, Object> facts) {
        return call(() -> http.post().uri("/report").body(Map.of("kind", kind.name(), "facts", facts))
                .retrieve().body(ReportResult.class));
    }

    private static <T> T call(java.util.function.Supplier<T> request) {
        try {
            return request.get();
        } catch (RestClientException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Fraud service unavailable, try again later");
        }
    }
}
