package com.ieltspath.learning.domain.review.vo;

import java.util.UUID;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

/** {@code theoryReason} is set when the review starts at {@link ReviewStage#THEORY}. */
public record PracticeReviewCandidate(UUID reviewId, UUID lessonId, UUID knowledgePointId, LearningSkill skill,
                                      UUID sourceAttemptId, double kpPercent, ReviewStage stage,
                                      TheoryReason theoryReason, boolean blocking) {}
