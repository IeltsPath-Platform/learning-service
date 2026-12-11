package com.ieltspath.learning.application.shared.exception;

/** Access Service could not be reached, timed out, or rejected the request (for example an expired token). */
public class AccessUnavailableException extends RuntimeException {
    private final Integer status;
    public AccessUnavailableException(Integer status) {
        super("Access Service request failed (status " + status + ")");
        this.status = status;
    }

    public Integer status() { return status; }
}
