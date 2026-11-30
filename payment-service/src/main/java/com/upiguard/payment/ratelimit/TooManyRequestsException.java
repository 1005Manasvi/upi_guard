package com.upiguard.payment.ratelimit;

import com.upiguard.payment.common.ApiException;
import org.springframework.http.HttpStatus;

public class TooManyRequestsException extends ApiException {

    private final long retryAfterSeconds;

    public TooManyRequestsException(long retryAfterSeconds) {
        this("Too many requests. Try again in " + retryAfterSeconds
                + (retryAfterSeconds == 1 ? " second." : " seconds."), retryAfterSeconds);
    }

    public TooManyRequestsException(String message, long retryAfterSeconds) {
        super(HttpStatus.TOO_MANY_REQUESTS, message);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
