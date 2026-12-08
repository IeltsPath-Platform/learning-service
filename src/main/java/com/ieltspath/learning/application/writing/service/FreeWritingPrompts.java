package com.ieltspath.learning.application.writing.service;

import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.List;
import com.ieltspath.learning.application.practice.service.ItemGrading;

/** The writing prompts a learner may write free essays for: the essay questions of a practice test. */
@Component
public class FreeWritingPrompts {
    private static final String PRACTICE_TEST = "PRACTICE_TEST";

    private final PracticeContent content;

    public FreeWritingPrompts(PracticeContent content) {
        this.content = content;
    }

    /** The essay question of the practice test; 422 when the package is not a practice test, 404 when it has no such essay. */
    public Item find(UUID packageVersionId, UUID questionVersionId) {
        return resolve(packageVersionId, questionVersionId).item();
    }

    public ResolvedPrompt resolve(UUID packageVersionId, UUID questionVersionId) {
        var version = content.getPackageVersion(packageVersionId);
        if (!PRACTICE_TEST.equals(version.packageType())) {
            throw new LearningRequestException(422, "NOT_A_PRACTICE_TEST",
                    "Luyện viết tự do chỉ áp dụng cho đề bài thuộc bài luyện tập.");
        }
        Item item = ItemGrading.orderedItems(version).stream()
                .filter(candidate -> candidate.questionVersionId().equals(questionVersionId))
                .filter(ItemGrading::isEssay)
                // A short writing prompt needs its checklist, which free writing never grades against.
                .filter(candidate -> candidate.answerSpec() == null
                        || !"SHORT".equals(candidate.answerSpec().get("task")))
                .findFirst()
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND",
                        "Không tìm thấy đề bài viết này trong bài luyện tập."));
        return new ResolvedPrompt(item, version.requiredFeatureKey());
    }

    public record ResolvedPrompt(Item item, String requiredFeatureKey) {}
}
