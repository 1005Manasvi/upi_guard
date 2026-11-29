package com.upiguard.payment.transfer;

public enum TransactionStatus {
    SUCCESS,
    /** Stopped by the fraud check before any money moved. */
    BLOCKED
}
