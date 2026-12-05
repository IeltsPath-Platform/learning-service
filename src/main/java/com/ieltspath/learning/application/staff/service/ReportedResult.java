package com.ieltspath.learning.application.staff.service;

import com.ieltspath.learning.application.assessment.result.TestEssayGrade;
import com.ieltspath.learning.application.writing.port.AssessmentEssayLookup.EssayRecord;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The AI grading result a report is about, read from where Learning keeps it. A result is reportable only when it is
 * graded and visible to the learner: a Writing or Speaking submission in status GRADED (a submission sent to an
 * examiner never is), an Assessment essay whose grading job finished with a grade for it, or the Speaking part of a
 * placement test whose grading job finished with a result.
 */
public sealed interface ReportedResult {
    boolean reportable();

    /** Points the grading charged; 0 when it was free. */
    int pointCost();

    /** The ledger entry of the charge; null when nothing was charged. */
    UUID debitLedgerEntryId();

    /** When the AI graded the result; null when that is not known. */
    Instant gradedAt();

    /** The Assessment attempt an essay belongs to; null for a Writing or Speaking submission. */
    default UUID attemptId() { return null; }

    Display display();

    /** What an examiner reads: the prompt, the learner's text, and the stored AI grading. */
    record Display(String question, String text, BigDecimal overallBand, Object result) {}

    record Writing(WritingSubmission submission) implements ReportedResult {
        @Override public boolean reportable() { return submission.status() == WritingSubmissionStatus.GRADED; }
        @Override public int pointCost() { return submission.pointCost(); }
        @Override public UUID debitLedgerEntryId() { return submission.ledgerEntryId(); }
        @Override public Instant gradedAt() { return submission.gradedAt(); }

        @Override
        public Display display() {
            return new Display(submission.prompt().stem(), submission.essayText(), submission.overallBand(),
                    submission.grade());
        }
    }

    record Speaking(SpeakingSubmission submission) implements ReportedResult {
        @Override public boolean reportable() { return submission.status() == SpeakingSubmissionStatus.GRADED; }
        @Override public int pointCost() { return submission.pointCost(); }
        @Override public UUID debitLedgerEntryId() { return submission.debitLedgerEntryId(); }
        @Override public Instant gradedAt() { return submission.gradedAt(); }

        /** The result is what the learner reads ({@code display}); the transcripts in it are the learner's words. */
        @Override
        public Display display() {
            Map<String, Object> shown = learnerDisplay(submission.result());
            return new Display(null, shown == null ? null : transcripts(shown), submission.overallBand(), shown);
        }

        @SuppressWarnings("unchecked")
        private static Map<String, Object> learnerDisplay(Map<String, Object> stored) {
            return stored != null && stored.get("display") instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
        }

        static String transcripts(Map<String, Object> shown) {
            if (!(shown.get("transcripts") instanceof List<?> parts)) return null;
            StringBuilder text = new StringBuilder();
            for (Object part : parts) {
                if (!(part instanceof Map<?, ?> answer)) continue;
                if (!text.isEmpty()) text.append("\n\n");
                text.append("[Part ").append(answer.get("partNo")).append(" - Q").append(answer.get("questionNo"))
                        .append("] ").append(answer.get("question")).append('\n').append(answer.get("transcript"));
            }
            return text.toString();
        }
    }

    /**
     * The Speaking part of a placement test; {@code shown} is what the learner reads (the same display as Speaking
     * practice), null while the job has not graded it. Free, and it writes no learning evidence.
     */
    record PlacementSpeaking(UUID placementAttemptId, String status, Map<String, Object> shown, Instant completedAt)
            implements ReportedResult {
        @Override public boolean reportable() { return "GRADED".equals(status) && shown != null; }
        @Override public int pointCost() { return 0; }
        @Override public UUID debitLedgerEntryId() { return null; }
        @Override public Instant gradedAt() { return completedAt; }
        @Override public UUID attemptId() { return placementAttemptId; }

        @Override
        public Display display() {
            BigDecimal band = shown != null && shown.get("overallBand") instanceof Number number
                    ? new BigDecimal(number.toString()) : null;
            return new Display(null, shown == null ? null : Speaking.transcripts(shown), band, shown);
        }
    }

    /** {@code essay} is null while the grading job has not answered for the essay. */
    record AssessmentEssay(EssayRecord record, TestEssayGrade essay) implements ReportedResult {
        @Override
        public boolean reportable() {
            return "GRADED".equals(record.jobStatus()) && essay != null && essay.grade() != null;
        }

        @Override public int pointCost() { return 0; }
        @Override public UUID debitLedgerEntryId() { return null; }
        @Override public Instant gradedAt() { return record.completedAt(); }
        @Override public UUID attemptId() { return record.attemptId(); }

        @Override
        public Display display() {
            return new Display(record.stem(), essay == null ? null : essay.essayText(),
                    essay == null || essay.grade() == null ? null : essay.grade().overallBand(),
                    essay == null ? null : essay.grade());
        }
    }
}
