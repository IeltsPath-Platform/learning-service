package com.ieltspath.learning.application.assessment.usecase;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.assessment.result.TestEssayGrade;
import com.ieltspath.learning.application.writing.port.TestEssayGradeStore;
import com.ieltspath.learning.application.writing.port.TestEssayGradeStore.SentEssay;
import com.ieltspath.learning.domain.shared.repository.DeletedUserRepository;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

/**
 * Keeps the full detail of a test essay's grade for the learner to read. Nothing else happens here: Assessment decides
 * the test result, and the mastery evidence comes from that result.
 */
@Service
@RequiredArgsConstructor
public class RecordTestEssayGradeUseCase {
    /** {@code grade} is null when the essay was not graded; {@code failureCode} then says why. */
    public record Answer(UUID requestId, UUID userId, WritingGrade grade, String failureCode, Instant gradedAt) { }

    private static final String NOT_GRADED = "GRADING_FAILED";

    private final TestEssayGradeStore essays;
    private final DeletedUserRepository deletedUsers;
    private final ObjectMapper json;

    /** @throws UnknownTestEssayException when the essay itself has not arrived yet; the answer must be tried again */
    public void execute(Answer answer) {
        if (deletedUsers.isDeleted(answer.userId())) return;
        SentEssay essay = essays.find(answer.requestId()).orElseThrow(UnknownTestEssayException::new);
        // Assessment treats a grade without a band as no grade, so the learner is not shown one either.
        WritingGrade grade = answer.grade() == null || answer.grade().overallBand() == null ? null : answer.grade();
        String failureCode = grade != null ? null : answer.failureCode() == null ? NOT_GRADED : answer.failureCode();
        Boolean passed = grade == null || essay.passBand() == null ? null
                : grade.overallBand().compareTo(essay.passBand()) >= 0;
        var result = new TestEssayGrade(essay.attemptItemId(), essay.task(),
                essay.essayText().strip().split("\\s+").length, passed, essay.essayText(), grade, failureCode);
        essays.complete(essay.requestId(), failureCode, write(result), answer.gradedAt());
    }

    private String write(TestEssayGrade result) {
        try {
            return json.writeValueAsString(result);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("The grade of a test essay could not be written", exception);
        }
    }

    /** The answer overtook its essay, which is possible while the essay waits for another try. */
    public static class UnknownTestEssayException extends RuntimeException {
        public UnknownTestEssayException() {
            super("The essay of this answer is not stored yet");
        }
    }
}
