package com.ieltspath.learning.application.mastery.service;

import java.util.UUID;
import com.ieltspath.learning.application.shared.service.NameUuid;

public final class LessonEvidenceReference {
    private static final UUID DNS_NAMESPACE = NameUuid.DNS_NAMESPACE;
    private static final UUID LESSON_NAMESPACE = uuid5(DNS_NAMESPACE, "ielts-path:lesson_exercise");
    private static final UUID REVIEW_NAMESPACE = uuid5(DNS_NAMESPACE, "ielts-path:review_set");
    private static final UUID PRACTICE_NAMESPACE = uuid5(DNS_NAMESPACE, "ielts-path:practice_set");
    private static final UUID WRITING_NAMESPACE = uuid5(DNS_NAMESPACE, "ielts-path:lesson_writing");
    private static final UUID FREE_NAMESPACE = uuid5(DNS_NAMESPACE, "ielts-path:free_practice");
    private static final UUID PROBE_NAMESPACE = uuid5(DNS_NAMESPACE, "ielts-path:diagnostic_probe");
    private static final UUID HUMAN_REVIEW_NAMESPACE = uuid5(DNS_NAMESPACE, "ielts-path:human_review");
    /** Fixed by the AssessmentCompleted.v2 contract. */
    private static final UUID ASSESSMENT_NAMESPACE = UUID.fromString("6f0c1b2e-3d7a-4e59-9b8a-2c4d5e6f7a81");

    private LessonEvidenceReference() {}

    public static UUID create(UUID requestId, UUID questionVersionId, UUID kpId) {
        return uuid5(LESSON_NAMESPACE, requestId + ":" + questionVersionId + ":" + kpId);
    }

    /** Reference of review-set evidence; a separate namespace keeps it apart from lesson evidence. */
    public static UUID forReviewSet(UUID requestId, UUID questionVersionId, UUID kpId) {
        return uuid5(REVIEW_NAMESPACE, requestId + ":" + questionVersionId + ":" + kpId);
    }

    /**
     * Reference of an examiner's evidence for one knowledge point of one standalone review. The review id is unique per essay,
     * so a stored review is applied once per point.
     */
    public static UUID forHumanReview(UUID reviewSubmissionId, UUID kpId) {
        return uuid5(HUMAN_REVIEW_NAMESPACE, reviewSubmissionId + ":" + kpId);
    }

    public static UUID forDiagnosticProbe(UUID requestId, UUID questionVersionId, UUID kpId) {
        return uuid5(PROBE_NAMESPACE, requestId + ":" + questionVersionId + ":" + kpId);
    }

    public static UUID forPracticeSet(UUID requestId, UUID questionVersionId, UUID kpId) {
        return uuid5(PRACTICE_NAMESPACE, requestId + ":" + questionVersionId + ":" + kpId);
    }

    /** Reference of free-practice evidence; its own namespace keeps it apart from lesson Practice of the same set. */
    public static UUID forFreePractice(UUID requestId, UUID questionVersionId, UUID kpId) {
        return uuid5(FREE_NAMESPACE, requestId + ":" + questionVersionId + ":" + kpId);
    }

    /** Reference of essay evidence: one per graded submission and knowledge point. */
    public static UUID forWriting(UUID submissionId, UUID kpId) {
        return uuid5(WRITING_NAMESPACE, submissionId + ":" + kpId);
    }

    /** Reference of formal-result evidence: one per result version, item and knowledge point. */
    public static UUID forAssessment(UUID resultId, int resultVersion, UUID itemResultId, UUID kpId) {
        return uuid5(ASSESSMENT_NAMESPACE, resultId + ":" + resultVersion + ":" + itemResultId + ":" + kpId);
    }

    private static UUID uuid5(UUID namespace, String name) {
        return NameUuid.v5(namespace, name);
    }
}
