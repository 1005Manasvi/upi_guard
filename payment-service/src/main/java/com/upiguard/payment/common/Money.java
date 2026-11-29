package com.upiguard.payment.common;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Converts between rupee amounts used in the API and paise stored in the database. */
public final class Money {

    private Money() {
    }

    public static long toPaise(BigDecimal rupees) {
        try {
            return rupees.setScale(2, RoundingMode.UNNECESSARY).movePointRight(2).longValueExact();
        } catch (ArithmeticException e) {
            throw ApiException.badRequest("Amount can have at most 2 decimal places");
        }
    }

    public static String format(long paise) {
        return BigDecimal.valueOf(paise, 2).toPlainString();
    }
}
