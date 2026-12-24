package com.ieltspath.learning.application.writing.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.ieltspath.events.grading.WritingGradeV1;
import com.ieltspath.events.grading.WritingGradingRequestedV1;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

/**
 * Translates between Learning's own model and the contract of grading-service. The two grades have the same fields under
 * the same names, so the values are copied by name; a field the contract gains later is ignored here.
 */
@Component
public class WritingGradingContractMapper {
    /** Ends the routing key of the results Learning asked for. */
    public static final String REQUESTER = "learning";
    private static final String SOURCE = "learning-service";

    private final ObjectMapper byName;

    public WritingGradingContractMapper(ObjectMapper json) {
        this.byName = json.copy().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    /** Learning counts practice essays against the learner's day itself, so grading-service must not count them. */
    public WritingGradingRequestedV1 toRequest(UUID requestId, WritingSubmission submission, Instant now) {
        EssayPrompt prompt = submission.prompt();
        var checklist = prompt.checklist().stream().map(item -> new WritingGradingRequestedV1.ChecklistItem(item.code(),
                item.knowledgePointId(), item.criterion(), item.required())).toList();
        return new WritingGradingRequestedV1(requestId, WritingGradingRequestedV1.EVENT_TYPE, now, SOURCE,
                new WritingGradingRequestedV1.Data(REQUESTER, submission.id(), submission.practiceAttemptId(),
                        submission.userId(), false,
                        new WritingGradingRequestedV1.Prompt(prompt.questionVersionId(), prompt.stem(), prompt.task(),
                                prompt.minWords(), prompt.maxWords(), prompt.passBand(), prompt.chartFacts(),
                                prompt.knowledgePointIds(), prompt.format(), checklist),
                        submission.essayText()));
    }

    public WritingGrade toGrade(WritingGradeV1 grade) {
        return byName.convertValue(grade, WritingGrade.class);
    }
}