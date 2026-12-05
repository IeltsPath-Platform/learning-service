package com.ieltspath.learning.application.staff.result;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * What an examiner reads to decide a report: the report, the learner, and the reported result as stored. {@code text}
 * is the essay or the transcript of the recordings, {@code question} the prompt when there is one, and {@code result}
 * the AI grading (band, criteria, feedback). Text, band and result are null when the graded submission no longer exists.
 */
public record AiResultReportDetail(AiResultReportView report, UUID learnerId, String question, String text,
                                   BigDecimal overallBand, Object result) {
}
