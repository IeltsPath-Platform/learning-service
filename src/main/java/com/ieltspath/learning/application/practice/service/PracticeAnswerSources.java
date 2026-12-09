package com.ieltspath.learning.application.practice.service;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.speaking.service.SpeakingExaminerGrades;
import com.ieltspath.learning.application.speaking.service.SpeakingPracticeBand;
import com.ieltspath.learning.application.speaking.service.SpeakingPracticeSettings;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.HumanReviewOutcomeRepository;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The essays and recordings a practice set waits for before it can be submitted: what the learner wrote or said for
 * the set's open-answer items, whether it passed, and which of those gradings an examiner found wrong.
 */
@Component
public class PracticeAnswerSources {
    private final WritingSubmissionRepository essays;
    private final SpeakingSubmissionRepository speaking;
    private final HumanReviewOutcomeRepository outcomes;
    private final SpeakingPracticeSettings speakingSettings;
    private AiResultReportRepository aiReports;
    private SpeakingExaminerGrades examinerGrades;

    public PracticeAnswerSources(WritingSubmissionRepository essays, SpeakingSubmissionRepository speaking,
                                 HumanReviewOutcomeRepository outcomes, SpeakingPracticeSettings speakingSettings) {
        this.essays = essays;
        this.speaking = speaking;
        this.outcomes = outcomes;
        this.speakingSettings = speakingSettings;
    }

    /** Optional: without it only an AI-graded recording counts. */
    @Autowired(required = false)
    public void setExaminerGrades(SpeakingExaminerGrades examinerGrades) {
        this.examinerGrades = examinerGrades;
    }

    /** Optional: without reports no grading is ever discredited. */
    @Autowired(required = false)
    public void setAiReports(AiResultReportRepository aiReports) {
        this.aiReports = aiReports;
    }

    /** An essay the attempt counts: its submission, whether it passed, and whether an examiner (not the AI) graded it. */
    public record GradedEssay(WritingSubmission submission, boolean passed, boolean byExaminer) { }

    /**
     * The newest submission of each essay of the set, keyed by question. An essay is ready when the AI has graded it, or when an
     * examiner has graded it (its result is applied). Otherwise the learner is asked to wait.
     */
    public Map<UUID, GradedEssay> gradedEssays(UUID userId, PracticeAttempt attempt, PackageVersion version) {
        var essayItems = ItemGrading.orderedItems(version).stream().filter(ItemGrading::isEssay).toList();
        if (essayItems.isEmpty()) return Map.of();
        var latest = essays.latestForPractice(userId, attempt.id());
        Map<UUID, GradedEssay> graded = new HashMap<>();
        for (var item : essayItems) {
            var submission = latest.get(item.questionVersionId());
            if (submission != null && submission.status() == WritingSubmissionStatus.GRADED) {
                graded.put(item.questionVersionId(), new GradedEssay(submission, Boolean.TRUE.equals(submission.passed()), false));
                continue;
            }
            var examiner = submission == null || submission.status() != WritingSubmissionStatus.AWAITING_EXAMINER
                    ? Optional.<HumanReviewOutcomeRepository.ExaminerResult>empty()
                    : outcomes.resultOf(submission.id());
            if (examiner.isEmpty()) {
                throw new LearningRequestException(409, "ESSAY_NOT_GRADED",
                        "Vui lòng nộp tất cả bài viết trong bộ đề và chờ chấm xong trước.");
            }
            graded.put(item.questionVersionId(), new GradedEssay(submission, examiner.get().passed(), true));
        }
        return graded;
    }

    /** Whether an examiner has already graded this essay and its result been applied. */
    public boolean hasExaminerResult(UUID submissionId) {
        return outcomes.resultOf(submissionId).isPresent();
    }

    public Set<UUID> examinerAppliedQuestionPoints(Map<UUID, GradedEssay> gradedEssays) {
        return outcomes.questionPointsApplied(gradedEssays.values().stream().map(essay -> essay.submission().id()).toList());
    }

    /**
     * The recorded answer of the attempt, which must be GRADED before the attempt can be submitted. One submission
     * answers every recorded item of the set, so each of them must be one of its questions.
     */
    public Map<UUID, SpeakingSubmission> gradedRecordings(UUID userId, PracticeAttempt attempt, PackageVersion version) {
        var recordedItems = ItemGrading.orderedItems(version).stream().filter(ItemGrading::isSpeaking).toList();
        if (recordedItems.isEmpty()) return Map.of();
        SpeakingSubmission latest = speaking.findLatestForAttempt(userId, attempt.id()).orElseThrow(
                () -> new LearningRequestException(409, "SPEAKING_NOT_GRADED",
                        "Vui lòng ghi âm câu trả lời và chờ chấm xong trước."));
        // An answer an examiner has graded counts like an AI-graded one; one still with its examiner does not yet.
        SpeakingSubmission answer = latest.status() == SpeakingSubmissionStatus.GRADED ? latest
                : examinerGrades == null ? null : examinerGrades.gradedView(latest).orElse(null);
        if (answer == null) {
            throw new LearningRequestException(409, "SPEAKING_NOT_GRADED",
                    latest.status() == SpeakingSubmissionStatus.AWAITING_EXAMINER
                            ? "Giáo viên chưa chấm xong bài nói. Bạn có thể nộp bài khi có kết quả."
                            : "Vui lòng ghi âm câu trả lời và chờ chấm xong trước.");
        }
        Map<UUID, SpeakingSubmission> graded = new HashMap<>();
        for (var item : recordedItems) {
            if (answer.recordingFor(item.questionVersionId()).isEmpty()) {
                throw new LearningRequestException(409, "SPEAKING_NOT_GRADED",
                        "Vui lòng ghi âm câu trả lời và chờ chấm xong trước.");
            }
            graded.put(item.questionVersionId(), answer);
        }
        return graded;
    }

    /**
     * The ids of the gradings of this set whose score an examiner found wrong (an accepted report). Such a grading still
     * decides the pass, but is no evidence and raises no review.
     */
    public Set<UUID> discreditedGradings(UUID userId, Map<UUID, GradedEssay> essaysByQuestion,
                                         Map<UUID, SpeakingSubmission> recordedByQuestion) {
        Set<UUID> gradingIds = new HashSet<>();
        essaysByQuestion.values().forEach(essay -> {
            if (essay.submission() != null && essay.submission().id() != null) gradingIds.add(essay.submission().id());
        });
        recordedByQuestion.values().forEach(recording -> { if (recording.id() != null) gradingIds.add(recording.id()); });
        return aiReports == null || gradingIds.isEmpty() ? Set.of() : aiReports.acceptedForScore(userId, gradingIds);
    }

    /** Passes at the item's own band, or at the practice default when the item names none. */
    public boolean recordedPassed(Item item, SpeakingSubmission answer) {
        BigDecimal band = SpeakingPracticeBand.of(answer);
        return band != null && band.doubleValue() >= passBandOf(item);
    }

    /** The item's own pass band, or the practice default when the item names none. */
    public double passBandOf(Item item) {
        return item != null && item.answerSpec().get("passBand") instanceof Number band ? band.doubleValue()
                : speakingSettings.passBand();
    }
}
