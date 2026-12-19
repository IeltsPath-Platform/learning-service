package com.ieltspath.learning.application.shared.port;

import com.ieltspath.learning.domain.shared.vo.LearningSkill;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Everything the learning service reads from Content. Each consumer depends on the narrow port that holds what it
 * needs ({@link CurriculumContent}, {@link PracticeContent}, {@link TestPackageContent}, {@link KnowledgeContent},
 * {@link GradingContent}); this interface only composes them for the one adapter and owns the records they exchange.
 */
public interface LearningContentClient
        extends CurriculumContent, PracticeContent, TestPackageContent, KnowledgeContent, GradingContent {
    record ProgressMetadata(String revision, boolean complete, List<ProgressLesson> lessons) {}
    record ProgressLesson(UUID courseId, String courseName, BigDecimal bandLevel, UUID topicId,
                          UUID lessonId, Set<LearningSkill> skills) {}

    /** {@code summaryMarkdown} is {@code null} when the lesson has none; links are in order. */
    record LessonResources(UUID lessonId, String summaryMarkdown, List<ResourceLink> slides,
                           List<ResourceLink> documents) {
        public LessonResources {
            slides = slides == null ? List.of() : List.copyOf(slides);
            documents = documents == null ? List.of() : List.copyOf(documents);
        }
    }

    record ResourceLink(UUID id, String title, String url, int sortOrder) {}

    record PracticeTestMilestone(UUID packageId, UUID packageVersionId, String code, String title,
                                 int afterTopicSequence) {}

    record PlacementPackage(UUID packageId, UUID packageVersionId, String code,
                            com.ieltspath.learning.domain.assessment.vo.PlacementPool pool) {}

    record MockPackage(UUID packageId, UUID packageVersionId, String code, String title, boolean premiumOnly,
                       String examQuarter) {
        public MockPackage(UUID packageId, UUID packageVersionId, String code, String title, boolean premiumOnly) {
            this(packageId, packageVersionId, code, title, premiumOnly, null);
        }
    }

    record PracticeTestKeys(Map<UUID, UUID> packageByVersion, Map<UUID, PracticeTestQuestionKey> byQuestion) {}

    record PracticeTestQuestionKey(UUID packageId, Integer partNo) {}

    record SuggestionCandidates(List<PackageCandidate> packages, List<LessonCandidate> lessons) {}
    record PackageCandidate(UUID packageId, UUID packageVersionId, String type, String title,
                            List<UUID> knowledgePointIds, BigDecimal band, String skill) {}
    /**
     * {@code courseId}, {@code skillPosition} and {@code skills} are null from an older Content; a null course is open to
     * everyone. {@code skills} is the reading gate's set, which the paywall checks; {@code skill} is for display.
     */
    record LessonCandidate(UUID lessonId, UUID topicId, String title, List<UUID> knowledgePointIds, BigDecimal band,
                           String skill, int sortOrder, UUID courseId, Integer skillPosition,
                           Set<LearningSkill> skills) {}


    record Rubric(String code, String task, int version, String sourceNote, String systemPrompt,
                  List<RubricCriterion> criteria, List<RubricExample> examples) {
        public Rubric(String code, String task, int version, String sourceNote, List<RubricCriterion> criteria,
                      List<RubricExample> examples) {
            this(code, task, version, sourceNote, null, criteria, examples);
        }
    }
    /** {@code knowledgePointId} is the point the criterion is evidence for; null when Content does not map it. */
    record RubricCriterion(String code, String name, String description, int sortOrder,
                           List<RubricBandDescriptor> bandDescriptors, UUID knowledgePointId,
                           List<SubKnowledgePoint> subKnowledgePoints) {
        public RubricCriterion {
            subKnowledgePoints = subKnowledgePoints == null ? List.of() : List.copyOf(subKnowledgePoints);
        }

        public RubricCriterion(String code, String name, String description, int sortOrder,
                               List<RubricBandDescriptor> bandDescriptors) {
            this(code, name, description, sortOrder, bandDescriptors, null, List.of());
        }

        public RubricCriterion(String code, String name, String description, int sortOrder,
                               List<RubricBandDescriptor> bandDescriptors, UUID knowledgePointId) {
            this(code, name, description, sortOrder, bandDescriptors, knowledgePointId, List.of());
        }
    }
    record SubKnowledgePoint(UUID id, String code, String name, String description) {}
    record RubricBandDescriptor(java.math.BigDecimal band, String descriptor) {}
    record RubricExample(java.math.BigDecimal band, String prompt, String essay, String commentary) {}
    /**
     * {@code modelDefinition} is the English definition shown to the grader model, null when Content has none.
     * {@code writingTasks} lists TASK_1 or TASK_2; an empty list (also what an older Content sends) means both tasks.
     * {@code skills} are the skills the code applies to (READING, LISTENING, WRITING, SPEAKING); empty when Content sends none.
     */
    record ErrorType(String code, String name, String category, int severity, String fixHint, UUID knowledgePointId,
                     String modelDefinition, List<String> writingTasks, Boolean modelSelectable, List<String> skills) {
        public ErrorType {
            writingTasks = writingTasks == null ? List.of() : List.copyOf(writingTasks);
            skills = skills == null ? List.of() : List.copyOf(skills);
        }

        public ErrorType(String code, String name, String category, int severity, String fixHint, UUID knowledgePointId,
                         String modelDefinition, List<String> writingTasks, Boolean modelSelectable) {
            this(code, name, category, severity, fixHint, knowledgePointId, modelDefinition, writingTasks, modelSelectable,
                    List.of());
        }

        /** An older Content that does not send the flag leaves it null, which reads as selectable. */
        public ErrorType(String code, String name, String category, int severity, String fixHint, UUID knowledgePointId,
                         String modelDefinition, List<String> writingTasks) {
            this(code, name, category, severity, fixHint, knowledgePointId, modelDefinition, writingTasks, null);
        }

        /**
         * False for a code that describes the whole essay (no overview, no position, a part of the question missed): the
         * model is not offered it, because it has no passage to quote and the essay-level checks report it.
         */
        public boolean selectableByModel() {
            return !Boolean.FALSE.equals(modelSelectable);
        }

        public ErrorType(String code, String name, String category, int severity, String fixHint, UUID knowledgePointId) {
            this(code, name, category, severity, fixHint, knowledgePointId, null, List.of());
        }

        public ErrorType(String code, String name, String category, int severity, String fixHint) {
            this(code, name, category, severity, fixHint, null);
        }

        /**
         * Whether a Writing grader for the given task may use this code. A short writing prompt accepts every approved
         * code: Content only scopes a code to the two IELTS tasks.
         */
        public boolean appliesToWritingTask(String task) {
            return "SHORT".equals(task) || writingTasks.isEmpty() || writingTasks.contains(task);
        }
    }

    /** The given skills in enum order, or the single legacy skill when Content did not send any. */
    static Set<LearningSkill> skillsOrSingle(Collection<LearningSkill> skills, LearningSkill single) {
        EnumSet<LearningSkill> result = EnumSet.noneOf(LearningSkill.class);
        if (skills != null) skills.stream().filter(Objects::nonNull).forEach(result::add);
        else if (single != null) result.add(single);
        return Collections.unmodifiableSet(result);
    }

    /**
     * {@code requiredFeatureKey} is the Access feature needed to learn the topic; null means free. {@code skills} are
     * the skills its lessons teach; a response without them falls back to {@code skill}. {@code lessonCount} is the
     * number of published lessons; 0 from Content that does not send it. {@code description} can be null.
     */
    record Topic(UUID topicId, String code, String name, int sortOrder, String requiredFeatureKey,
                 List<KnowledgePoint> knowledgePoints, LearningSkill skill, boolean hasTopicTest, Course course,
                 Set<LearningSkill> skills, Boolean active, int lessonCount, String description) {
        public Topic {
            skills = skillsOrSingle(skills, skill);
            active = active == null || active;
        }
        public Topic(UUID topicId, String code, String name, int sortOrder, String requiredFeatureKey,
                     List<KnowledgePoint> knowledgePoints, LearningSkill skill, boolean hasTopicTest, Course course,
                     Set<LearningSkill> skills, Boolean active, int lessonCount) {
            this(topicId, code, name, sortOrder, requiredFeatureKey, knowledgePoints, skill, hasTopicTest, course,
                    skills, active, lessonCount, null);
        }
        public Topic(UUID topicId, String code, String name, int sortOrder, String requiredFeatureKey,
                     List<KnowledgePoint> knowledgePoints, LearningSkill skill, boolean hasTopicTest, Course course,
                     Set<LearningSkill> skills, Boolean active) {
            this(topicId, code, name, sortOrder, requiredFeatureKey, knowledgePoints, skill, hasTopicTest, course,
                    skills, active, 0, null);
        }
        public Topic(UUID topicId, String code, String name, int sortOrder, String requiredFeatureKey,
                     List<KnowledgePoint> knowledgePoints, LearningSkill skill, boolean hasTopicTest, Course course,
                     Set<LearningSkill> skills) {
            this(topicId, code, name, sortOrder, requiredFeatureKey, knowledgePoints, skill, hasTopicTest, course,
                    skills, true, 0, null);
        }
        public Topic(UUID topicId, String code, String name, int sortOrder, String requiredFeatureKey,
                     List<KnowledgePoint> knowledgePoints, LearningSkill skill, boolean hasTopicTest, Course course) {
            this(topicId, code, name, sortOrder, requiredFeatureKey, knowledgePoints, skill, hasTopicTest, course,
                    null, true, 0, null);
        }
        public Topic(UUID topicId, String code, String name, int sortOrder, String requiredFeatureKey,
                     List<KnowledgePoint> knowledgePoints, LearningSkill skill, boolean hasTopicTest) {
            this(topicId, code, name, sortOrder, requiredFeatureKey, knowledgePoints, skill, hasTopicTest, null);
        }
        public Topic(UUID topicId, String code, String name, int sortOrder, String requiredFeatureKey,
                     List<KnowledgePoint> knowledgePoints) {
            this(topicId, code, name, sortOrder, requiredFeatureKey, knowledgePoints, null, true, null);
        }
        public Topic(UUID topicId, String code, String name, int sortOrder, List<KnowledgePoint> knowledgePoints) {
            this(topicId, code, name, sortOrder, null, knowledgePoints);
        }
    }

    record Course(UUID courseId, String code, String name, BigDecimal bandLevel, boolean hasCourseTest, Boolean active,
                  String coverImageUrl, String description, Map<LearningSkill, Integer> skillUnlockPoints,
                  Integer comboUnlockPoints, List<LearningSkill> availableSkills, String bannerImageUrl) {
        public Course {
            active = active == null || active;
            skillUnlockPoints = skillUnlockPoints == null ? Map.of() : Map.copyOf(skillUnlockPoints);
            availableSkills = availableSkills == null ? List.of() : List.copyOf(availableSkills);
        }

        public Course(UUID courseId, String code, String name, BigDecimal bandLevel, boolean hasCourseTest,
                      Boolean active, String coverImageUrl, String description,
                      Map<LearningSkill, Integer> skillUnlockPoints, Integer comboUnlockPoints,
                      List<LearningSkill> availableSkills) {
            this(courseId, code, name, bandLevel, hasCourseTest, active, coverImageUrl, description,
                    skillUnlockPoints, comboUnlockPoints, availableSkills, null);
        }

        public Course(UUID courseId, String code, String name, BigDecimal bandLevel, boolean hasCourseTest,
                      Boolean active, String coverImageUrl, String description) {
            this(courseId, code, name, bandLevel, hasCourseTest, active, coverImageUrl, description, Map.of(), null,
                    List.of());
        }

        public Course(UUID courseId, String code, String name, BigDecimal bandLevel, boolean hasCourseTest,
                      Boolean active) {
            this(courseId, code, name, bandLevel, hasCourseTest, active, null, null, Map.of(), null, List.of());
        }

        public Course(UUID courseId, String code, String name, BigDecimal bandLevel, boolean hasCourseTest) {
            this(courseId, code, name, bandLevel, hasCourseTest, true);
        }
    }

    /** {@code cefrLevel} ({@code A1} to {@code C2}) and {@code canDo} are null when Content has not set them. */
    record KnowledgePoint(UUID id, String code, String name, String learningType, String skill,
                          String description, boolean hasPracticeSet, String cefrLevel, String canDo,
                          UUID parentKnowledgePointId, String errorCode, Integer earliestLessonPosition) {
        public KnowledgePoint(UUID id, String code, String name, String learningType, String skill,
                              String description, boolean hasPracticeSet, String cefrLevel, String canDo,
                              UUID parentKnowledgePointId, String errorCode) {
            this(id, code, name, learningType, skill, description, hasPracticeSet, cefrLevel, canDo,
                    parentKnowledgePointId, errorCode, null);
        }
        public KnowledgePoint(UUID id, String code, String name, String learningType, String skill,
                              String description, boolean hasPracticeSet, String cefrLevel, String canDo) {
            this(id, code, name, learningType, skill, description, hasPracticeSet, cefrLevel, canDo, null, null, null);
        }
        public KnowledgePoint(UUID id, String code, String name, String learningType, String skill,
                              String description, boolean hasPracticeSet) {
            this(id, code, name, learningType, skill, description, hasPracticeSet, null, null, null, null, null);
        }
    }

    record LessonSummary(UUID lessonId, UUID topicId, String code, String title, String summary,
                         int sortOrder, List<UUID> knowledgePointIds, List<UUID> exerciseBlockIds,
                         Set<LearningSkill> skills, Integer estimatedMinutes, UUID courseId,
                         LearningSkill skill, Integer skillPosition) {
        public LessonSummary {
            skills = skillsOrSingle(skills, skill);
        }
        public LessonSummary(UUID lessonId, UUID topicId, String code, String title, String summary,
                             int sortOrder, List<UUID> knowledgePointIds, List<UUID> exerciseBlockIds,
                             Set<LearningSkill> skills, Integer estimatedMinutes) {
            this(lessonId, topicId, code, title, summary, sortOrder, knowledgePointIds, exerciseBlockIds, skills,
                    estimatedMinutes, null, null, null);
        }
        public LessonSummary(UUID lessonId, UUID topicId, String code, String title, String summary,
                             int sortOrder, List<UUID> knowledgePointIds, List<UUID> exerciseBlockIds,
                             Set<LearningSkill> skills) {
            this(lessonId, topicId, code, title, summary, sortOrder, knowledgePointIds, exerciseBlockIds, skills, null,
                    null, null, null);
        }
        public LessonSummary(UUID lessonId, UUID topicId, String code, String title, String summary,
                             int sortOrder, List<UUID> knowledgePointIds, List<UUID> exerciseBlockIds) {
            this(lessonId, topicId, code, title, summary, sortOrder, knowledgePointIds, exerciseBlockIds, null, null,
                    null, null, null);
        }
    }

    /** {@code skills} are the skills the lesson teaches; a response without them falls back to {@code skill}. */
    record Lesson(UUID lessonId, UUID topicId, String code, String title, String summary,
                  int sortOrder, List<UUID> knowledgePointIds, List<Block> blocks, LearningSkill skill,
                  Set<LearningSkill> skills, UUID courseId, Integer skillPosition) {
        public Lesson {
            skills = skillsOrSingle(skills, skill);
        }
        public Lesson(UUID lessonId, UUID topicId, String code, String title, String summary,
                      int sortOrder, List<UUID> knowledgePointIds, List<Block> blocks, LearningSkill skill,
                      Set<LearningSkill> skills) {
            this(lessonId, topicId, code, title, summary, sortOrder, knowledgePointIds, blocks, skill, skills, null,
                    null);
        }
        public Lesson(UUID lessonId, UUID topicId, String code, String title, String summary,
                      int sortOrder, List<UUID> knowledgePointIds, List<Block> blocks, LearningSkill skill) {
            this(lessonId, topicId, code, title, summary, sortOrder, knowledgePointIds, blocks, skill, null, null, null);
        }
        public Lesson(UUID lessonId, UUID topicId, String code, String title, String summary,
                      int sortOrder, List<UUID> knowledgePointIds, List<Block> blocks) {
            this(lessonId, topicId, code, title, summary, sortOrder, knowledgePointIds, blocks, null, null, null, null);
        }
    }

    /** {@code blockKind} is {@code EXERCISE} or {@code ESSAY} on exercise blocks; absent means {@code EXERCISE}. */
    /** {@code knowledgePointIds}: the KPs a TEXT block teaches, or the KPs of an exercise block's questions. */
    record Block(UUID blockId, String blockType, int sortOrder, String textContent, Asset asset,
                 List<UUID> vocabularySenseIds, List<Question> questions, String blockKind,
                 List<UUID> knowledgePointIds) {
        public Block(UUID blockId, String blockType, int sortOrder, String textContent, Asset asset,
                     List<UUID> vocabularySenseIds, List<Question> questions, String blockKind) {
            this(blockId, blockType, sortOrder, textContent, asset, vocabularySenseIds, questions, blockKind, null);
        }

        public Block(UUID blockId, String blockType, int sortOrder, String textContent, Asset asset,
                     List<UUID> vocabularySenseIds, List<Question> questions) {
            this(blockId, blockType, sortOrder, textContent, asset, vocabularySenseIds, questions, null);
        }

        public boolean isExercise() {
            return "EXERCISE".equals(blockType) && !isEssay();
        }

        public boolean isEssay() {
            return "EXERCISE".equals(blockType) && "ESSAY".equals(blockKind);
        }
    }

    /**
     * {@code assets} are the images of an essay question; Content omits them elsewhere. {@code questionId} is the
     * question that all versions share; null from a Content that does not send it yet.
     */
    record Question(UUID questionVersionId, int sortOrder, String stem, List<Option> options,
                    Map<String, Object> answerSpec, String explanation, List<UUID> knowledgePointIds,
                    List<QuestionAsset> assets, String hint, UUID questionId) {
        public Question(UUID questionVersionId, int sortOrder, String stem, List<Option> options,
                        Map<String, Object> answerSpec, String explanation, List<UUID> knowledgePointIds,
                        List<QuestionAsset> assets, String hint) {
            this(questionVersionId, sortOrder, stem, options, answerSpec, explanation, knowledgePointIds, assets, hint,
                    null);
        }

        public Question(UUID questionVersionId, int sortOrder, String stem, List<Option> options,
                        Map<String, Object> answerSpec, String explanation, List<UUID> knowledgePointIds,
                        List<QuestionAsset> assets) {
            this(questionVersionId, sortOrder, stem, options, answerSpec, explanation, knowledgePointIds, assets, null);
        }

        public Question(UUID questionVersionId, int sortOrder, String stem, List<Option> options,
                        Map<String, Object> answerSpec, String explanation, List<UUID> knowledgePointIds) {
            this(questionVersionId, sortOrder, stem, options, answerSpec, explanation, knowledgePointIds, null);
        }
    }

    record QuestionAsset(UUID assetId, String assetType, String mediaUrl, String altText, int sortOrder) {
    }

    record Option(String optionKey, String content, int sortOrder) {
    }

    /** For {@code AUDIO}, {@code textContent} is the transcript and {@code mediaUrl} the playable URL. */
    record Asset(UUID id, String assetType, String textContent, String mediaReference,
                 Integer durationSeconds, String mediaUrl) {
        public Asset(UUID id, String assetType, String textContent, String mediaReference, Integer durationSeconds) {
            this(id, assetType, textContent, mediaReference, durationSeconds, null);
        }
    }

    record TestPackage(UUID packageId, UUID packageVersionId, String code) {
    }

    /**
     * {@code band} is the band of the course the package belongs to and {@code requiredFeatureKey} the Access feature it
     * needs; both are null when Content does not say, which means no limit.
     */
    record PracticeSet(UUID packageId, UUID packageVersionId, String code, int questionCount,
                       int matchedQuestionCount, BigDecimal band, String requiredFeatureKey, int trapQuestionCount) {
        public PracticeSet(UUID packageId, UUID packageVersionId, String code, int questionCount,
                           int matchedQuestionCount, BigDecimal band, String requiredFeatureKey) {
            this(packageId, packageVersionId, code, questionCount, matchedQuestionCount, band, requiredFeatureKey, 0);
        }
        public PracticeSet(UUID packageId, UUID packageVersionId, String code, int questionCount,
                           int matchedQuestionCount) {
            this(packageId, packageVersionId, code, questionCount, matchedQuestionCount, null, null, 0);
        }
    }

    /** {@code skills} are the skills of the set's questions; empty from Content that does not send them. */
    record LessonPracticeSet(UUID packageId, UUID packageVersionId, String code, String title,
                             int questionCount, List<UUID> knowledgePointIds, String requiredFeatureKey,
                             Set<LearningSkill> skills) {
        public LessonPracticeSet {
            skills = skillsOrSingle(skills, null);
        }
        public LessonPracticeSet(UUID packageId, UUID packageVersionId, String code, String title,
                                 int questionCount, List<UUID> knowledgePointIds, String requiredFeatureKey) {
            this(packageId, packageVersionId, code, title, questionCount, knowledgePointIds, requiredFeatureKey, null);
        }
    }

    record TopicPracticeSets(List<LessonSets> lessons) {
        public record LessonSets(UUID lessonId, List<LessonPracticeSet> practiceSets) {}
    }

    /** {@code title} is the package's title; null from a Content that does not send it. */
    record PackageVersion(UUID packageVersionId, UUID packageId, String packageType, UUID topicId,
                          Map<String, Object> rules, List<Section> sections, String requiredFeatureKey, String title) {
        public PackageVersion(UUID packageVersionId, UUID packageId, String packageType, UUID topicId,
                              Map<String, Object> rules, List<Section> sections, String requiredFeatureKey) {
            this(packageVersionId, packageId, packageType, topicId, rules, sections, requiredFeatureKey, null);
        }

        public PackageVersion(UUID packageVersionId, UUID packageId, String packageType, UUID topicId,
                              Map<String, Object> rules, List<Section> sections) {
            this(packageVersionId, packageId, packageType, topicId, rules, sections, null, null);
        }
    }

    record Section(UUID sectionId, String title, String skill, String instructions, int sortOrder,
                   String passage, List<Item> items, SectionAudio audio) {
        public Section(UUID sectionId, String title, String skill, String instructions, int sortOrder,
                       String passage, List<Item> items) {
            this(sectionId, title, skill, instructions, sortOrder, passage, items, null);
        }
    }

    /** The transcript is an answer: learner responses expose it only after the permitted submission. */
    record SectionAudio(UUID assetId, String mediaUrl, Integer durationSeconds, String transcript) {
    }

    /** {@code questionId} is the question that all versions share; null from a Content that does not send it yet. */
    record Item(UUID questionVersionId, int sortOrder, String stem, List<Option> options,
                Map<String, Object> answerSpec, String explanation, String hint, BigDecimal maxScore,
                List<KnowledgePointMapping> knowledgePointMappings, String guide, List<WritingImage> images,
                UUID questionId) {
        public Item {
            images = images == null ? List.of() : List.copyOf(images);
        }

        public Item(UUID questionVersionId, int sortOrder, String stem, List<Option> options,
                    Map<String, Object> answerSpec, String explanation, String hint, BigDecimal maxScore,
                    List<KnowledgePointMapping> knowledgePointMappings, String guide, List<WritingImage> images) {
            this(questionVersionId, sortOrder, stem, options, answerSpec, explanation, hint, maxScore,
                    knowledgePointMappings, guide, images, null);
        }

        public Item(UUID questionVersionId, int sortOrder, String stem, List<Option> options,
                    Map<String, Object> answerSpec, String explanation, String hint, BigDecimal maxScore,
                    List<KnowledgePointMapping> knowledgePointMappings) {
            this(questionVersionId, sortOrder, stem, options, answerSpec, explanation, hint, maxScore,
                    knowledgePointMappings, null, List.of());
        }

        public Item(UUID questionVersionId, int sortOrder, String stem, List<Option> options,
                    Map<String, Object> answerSpec, String explanation, BigDecimal maxScore,
                    List<KnowledgePointMapping> knowledgePointMappings) {
            this(questionVersionId, sortOrder, stem, options, answerSpec, explanation, null, maxScore,
                    knowledgePointMappings);
        }
    }

    record WritingImage(String mediaUrl, String altText) {}

    record KnowledgePointMapping(UUID knowledgePointId, BigDecimal weight) {
    }
}
