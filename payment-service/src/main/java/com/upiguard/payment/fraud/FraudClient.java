package com.upiguard.payment.fraud;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;

@Component
public class FraudClient {

    private static final Logger log = LoggerFactory.getLogger(FraudClient.class);

    private final RestClient http;

    public FraudClient(RestClient.Builder builder,
                       @Value("${app.fraud.url}") String baseUrl,
                       @Value("${app.fraud.timeout-ms}") long timeoutMs) {
        // A short timeout: a slow fraud check must not hang the user's payment.
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(timeoutMs));
        factory.setReadTimeout(Duration.ofMillis(timeoutMs));
        this.http = builder.baseUrl(baseUrl).requestFactory(factory).build();
    }

    /** Never throws: if the service is down, slow or returns junk, the payment is marked UNSCORED (fail-open). */
    public FraudResult score(FraudRequest request) {
        try {
            FraudResult result = http.post().uri("/score").body(request).retrieve().body(FraudResult.class);
            return result != null && result.decision() != null ? result : FraudResult.unscored();
        } catch (RestClientException e) {
            log.warn("Fraud service unavailable, marking payment UNSCORED: {}", e.getMessage());
            return FraudResult.unscored();
        }
    }
}
