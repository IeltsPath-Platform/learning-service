package com.ieltspath.learning.application.curriculum.result;

import com.ieltspath.learning.domain.shared.vo.LearningSkill;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public record LessonResult(UUID lessonId, UUID topicId, String code, String title, String summary,
                           int sortOrder, String status, List<Block> blocks, LearningSkill skill,
                           Set<LearningSkill> skills, UUID courseId, Integer skillPosition) {
    public LessonResult {
        skills = skills == null ? (skill == null ? Set.of() : Set.of(skill)) : skills;
    }
    public LessonResult(UUID lessonId, UUID topicId, String code, String title, String summary,
                        int sortOrder, String status, List<Block> blocks, LearningSkill skill) {
        this(lessonId, topicId, code, title, summary, sortOrder, status, blocks, skill, null, null, null);
    }
    public LessonResult(UUID lessonId, UUID topicId, String code, String title, String summary,
                        int sortOrder, String status, List<Block> blocks, LearningSkill skill,
                        Set<LearningSkill> skills) {
        this(lessonId, topicId, code, title, summary, sortOrder, status, blocks, skill, skills, null, null);
    }
    public LessonResult(UUID lessonId, UUID topicId, String code, String title, String summary,
                        int sortOrder, String status, List<Block> blocks) {
        this(lessonId, topicId, code, title, summary, sortOrder, status, blocks, null, null, null, null);
    }
    /**
     * {@code blockKind} is set on exercise blocks; an essay block carries {@code essay} instead of questions, the
     * learner's {@code latestSubmission} (null when none) and {@code sampleAnswer} once the block has been passed.
     */
    public record Block(UUID blockId, String blockType, String blockKind, int sortOrder, String textContent,
                        Asset asset, List<UUID> vocabularySenseIds, Boolean passed,
                        List<Question> questions, List<Solution> solutions, EssayQuestion essay,
                        LatestSubmission latestSubmission, String sampleAnswer) {
        public Block(UUID blockId, String blockType, String blockKind, int sortOrder, String textContent,
                     Asset asset, List<UUID> vocabularySenseIds, Boolean passed,
                     List<Question> questions, List<Solution> solutions, EssayQuestion essay) {
            this(blockId, blockType, blockKind, sortOrder, textContent, asset, vocabularySenseIds, passed, questions,
                    solutions, essay, null, null);
        }
    }

    /** {@code overallBand} and {@code passed} are null unless the submission is GRADED (points debited). */
    public record LatestSubmission(UUID id, String status, BigDecimal overallBand, Boolean passed, boolean examinerFallbackAvailable) {
        public LatestSubmission(UUID id, String status, BigDecimal overallBand, Boolean passed) {
            this(id, status, overallBand, passed, false);
        }
    }

    /**
     * {@code textContent} is passage text; media assets carry {@code mediaUrl}. An audio transcript is set only once
     * the lesson is completed, because it gives the answers away.
     */
    public record Asset(UUID id, String assetType, String textContent, String mediaUrl, Integer durationSeconds,
                        String transcript) {}
    public record Question(UUID questionVersionId, int sortOrder, String stem, List<Option> options, String hint) {
        public Question(UUID questionVersionId, int sortOrder, String stem, List<Option> options) {
            this(questionVersionId, sortOrder, stem, options, null);
        }
    }
    public record Option(String optionKey, String content, int sortOrder) {}
    public record Solution(UUID questionVersionId, String correctAnswer, String explanation) {}
    /**
     * {@code format}, {@code maxWords} and {@code checklist} are set only for a short writing prompt, which has no pass
     * band; the checklist shows the learner what the answer must do, never the knowledge points behind it.
     */
    public record EssayQuestion(UUID questionVersionId, String stem, String task, Integer minWords,
                                BigDecimal passBand, List<Image> images, String format, Integer maxWords,
                                List<ChecklistCriterion> checklist) {
        public EssayQuestion {
            checklist = checklist == null ? List.of() : List.copyOf(checklist);
        }

        public EssayQuestion(UUID questionVersionId, String stem, String task, Integer minWords,
                             BigDecimal passBand, List<Image> images) {
            this(questionVersionId, stem, task, minWords, passBand, images, null, null, List.of());
        }
    }
    public record ChecklistCriterion(String code, String criterion) {}
    public record Image(String mediaUrl, String altText) {}
}
