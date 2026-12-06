package com.ieltspath.learning.application.staff.exception;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A refused request about an AI result report. The message is for the learner or examiner and is in Vietnamese;
 * {@code code} (when the client must react to the case) and the extra values reach the client in {@code details}.
 */
public class AiResultReportException extends RuntimeException {
    private final int status;
    private final Map<String, String> details;

    public AiResultReportException(int status, String code, String message) {
        this(status, code, message, Map.of());
    }

    public AiResultReportException(int status, String code, String message, Map<String, String> extra) {
        super(message);
        this.status = status;
        Map<String, String> all = new LinkedHashMap<>();
        if (code != null) all.put("code", code);
        all.putAll(extra);
        this.details = all.isEmpty() ? null : Map.copyOf(all);
    }

    public int getStatus() { return status; }

    /** The stable {@code code} and any extra values, such as the id of the report that already exists; null when none. */
    public Map<String, String> getDetails() { return details; }
}
