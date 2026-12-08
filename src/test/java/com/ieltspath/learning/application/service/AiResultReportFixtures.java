package com.ieltspath.learning.application.service;

import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.vo.SpeakingRecording;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Graded Writing and Speaking submissions for the tests of AI result reports. */
public final class AiResultReportFixtures {
    public static final Instant NOW = Instant.parse("2026-12-02T08:00:00Z");

    private AiResultReportFixtures() {}

    public static EssayPrompt prompt(UUID questionVersionId, List<UUID> knowledgePoints) {
        return new EssayPrompt(questionVersionId, "Some people think... Discuss.", "TASK_2", 250, new BigDecimal("6.0"),
                null, null, List.of(), knowledgePoints);
    }

    /** As above, for a prompt that names its question, so an essay on it can be the one that counts. */
    public static EssayPrompt prompt(UUID questionVersionId, UUID questionId, List<UUID> knowledgePoints) {
        return new EssayPrompt(questionVersionId, "Some people think... Discuss.", "TASK_2", 250, new BigDecimal("6.0"),
                null, null, List.of(), knowledgePoints, questionId);
    }

    /** A grade below the pass band whose criteria are evidence for the given knowledge points, one each. */
    public static WritingGrade grade(UUID... criterionPoints) {
        List<WritingGrade.Criterion> criteria = new ArrayList<>();
        String[] codes = {"TR", "CC", "LR", "GRA"};
        for (int index = 0; index < criterionPoints.length; index++) {
            criteria.add(new WritingGrade.Criterion(codes[index], new BigDecimal("5.0"), List.of("ok"), List.of("fix"),
                    criterionPoints[index], List.of(), List.of(), "descriptor"));
        }
        return new WritingGrade(criteria, List.of(), "Tóm tắt", new BigDecimal("5.0"));
    }

    private static WritingSubmission graded(WritingSubmission submission, WritingGrade grade, UUID ledger) {
        submission.recordGrade(grade);
        submission.markGraded(ledger);
        return submission;
    }

    public static WritingSubmission lessonEssay(UUID user, EssayPrompt prompt, WritingGrade grade, int cost,
                                                UUID ledger) {
        return graded(WritingSubmission.start(UUID.randomUUID(), user, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "My essay", 260, prompt, cost, NOW), grade, ledger);
    }

    public static WritingSubmission practiceEssay(UUID user, UUID attemptId, EssayPrompt prompt, WritingGrade grade,
                                                  int cost, UUID ledger) {
        return graded(WritingSubmission.startPractice(UUID.randomUUID(), user, UUID.randomUUID(), attemptId,
                UUID.randomUUID(), "My essay", 260, prompt, cost, NOW), grade, ledger);
    }

    public static WritingSubmission freeEssay(UUID user, EssayPrompt prompt, WritingGrade grade, int cost, UUID ledger) {
        return graded(WritingSubmission.startFree(UUID.randomUUID(), user, UUID.randomUUID(), "My essay", 260, prompt,
                cost, NOW), grade, ledger);
    }

    /** An essay of a lesson that waits for an examiner: nothing here is graded by the AI. */
    public static WritingSubmission essayForExaminer(UUID user, EssayPrompt prompt) {
        return WritingSubmission.startPracticeForExaminer(UUID.randomUUID(), user, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "My essay", 260, prompt, NOW);
    }

    /** A Speaking submission with one recording per question; {@code practiceAttemptId} is null for free practice. */
    public static SpeakingSubmission speaking(UUID user, UUID practiceAttemptId, SpeakingSubmissionStatus status,
                                              int cost, UUID ledger, UUID... questions) {
        SpeakingSubmission submission = mock(SpeakingSubmission.class);
        when(submission.id()).thenReturn(UUID.randomUUID());
        when(submission.userId()).thenReturn(user);
        when(submission.practiceAttemptId()).thenReturn(practiceAttemptId);
        when(submission.status()).thenReturn(status);
        when(submission.pointCost()).thenReturn(cost);
        when(submission.debitLedgerEntryId()).thenReturn(ledger);
        when(submission.overallBand()).thenReturn(new BigDecimal("6.0"));
        List<SpeakingRecording> recordings = new ArrayList<>();
        for (int index = 0; index < questions.length; index++) {
            recordings.add(SpeakingRecording.expected(questions[index], UUID.randomUUID(), 1, index + 1));
        }
        when(submission.recordings()).thenReturn(recordings);
        when(submission.result()).thenReturn(Map.of("display", Map.of("overallBand", "6.0", "transcripts", List.of(
                Map.of("partNo", 1, "questionNo", 1, "question", "Do you work?", "transcript", "I work as a nurse.")))));
        return submission;
    }
}
