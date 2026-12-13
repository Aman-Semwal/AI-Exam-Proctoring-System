package com.proctor.proctorbackend.common.exception;

/** The caller used up an allowance (e.g. AI question reading); maps to HTTP 429. */
public class RateLimitExceededException extends RuntimeException {
    public RateLimitExceededException(String message) {
        super(message);
    }
}
