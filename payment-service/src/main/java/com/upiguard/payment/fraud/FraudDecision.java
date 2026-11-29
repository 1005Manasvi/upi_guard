package com.upiguard.payment.fraud;

public enum FraudDecision {
    ALLOW,
    REVIEW,
    BLOCK,
    /** The fraud service could not be reached; the payment went through and should be reviewed later. */
    UNSCORED
}
