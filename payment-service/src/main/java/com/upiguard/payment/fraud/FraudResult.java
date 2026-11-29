package com.upiguard.payment.fraud;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record FraudResult(Double score, FraudDecision decision, List<Reason> reasons, String modelVersion) {

    /** One feature that pushed the score up, with its SHAP value (impact in log-odds). */
    public record Reason(String feature, Double value, double impact, String message) {
    }

    public static FraudResult unscored() {
        return new FraudResult(null, FraudDecision.UNSCORED, List.of(), null);
    }
}
