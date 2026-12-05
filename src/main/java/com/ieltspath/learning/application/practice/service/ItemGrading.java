package com.ieltspath.learning.application.practice.service;

import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Section;
import com.ieltspath.learning.domain.mastery.service.ErrorTagger;
import com.ieltspath.learning.domain.practice.service.AnswerSpecGrader;
import com.ieltspath.learning.domain.practice.service.PassMark;
import com.ieltspath.learning.domain.practice.vo.PracticeSubmission;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class ItemGrading {
    private final AnswerSpecGrader grader = new AnswerSpecGrader();
    private final ErrorTagger errorTagger = new ErrorTagger();

    public Graded grade(PackageVersion version, List<SubmitExerciseCommand.Answer> submitted) {
        return grade(version, submitted, "Bộ bài luyện tập");
    }

    public Graded grade(PackageVersion version, List<SubmitExerciseCommand.Answer> submitted, String subject) {
        return grade(version, submitted, subject, Map.of());
    }

    /**
     * {@code essays} gives whether each essay or recorded item passed; the learner answers only the other items. Such an item
     * without an entry cannot be graded here.
     */
    public Graded grade(PackageVersion version, List<SubmitExerciseCommand.Answer> submitted, String subject,
                        Map<UUID, Boolean> essays) {
        List<Item> items = orderedItems(version);
        List<UUID> objective = items.stream().filter(item -> !isOpenAnswer(item)).map(Item::questionVersionId).toList();
        Map<UUID, Object> answers;
        if (!objective.isEmpty() || submitted == null || !submitted.isEmpty()) {
            answers = AnswerSheet.require(objective, submitted == null ? List.of() : submitted);
        } else {
            answers = Map.of();
        }
        List<AnswerSpecGrader.Grade> grades = items.stream().map(item -> !isOpenAnswer(item)
                ? grader.grade(item.answerSpec(), answers.get(item.questionVersionId()))
                : essays.containsKey(item.questionVersionId())
                ? new AnswerSpecGrader.Grade(true, essays.get(item.questionVersionId()), null)
                : new AnswerSpecGrader.Grade(false, false, null)).toList();
        if (grades.stream().anyMatch(grade -> !grade.gradable())) {
            throw new LearningRequestException(422, "UNGRADABLE_EXERCISE",
                    subject + " có câu hỏi chưa được hỗ trợ chấm điểm. Vui lòng báo cho bộ phận hỗ trợ.");
        }
        int correct = (int) grades.stream().filter(AnswerSpecGrader.Grade::correct).count();
        List<LearningSkill> itemSkills = orderedSections(version).stream().flatMap(section -> {
            LearningSkill skill = skillOf(section);
            return section.items().stream().map(item -> skill);
        }).toList();
        List<PracticeSubmission.SkillScore> scores = skillScores(itemSkills, grades);
        boolean passed = scores.isEmpty() ? PassMark.passes(correct, items.size())
                : scores.stream().allMatch(PracticeSubmission.SkillScore::passed);
        List<String> errorCodes = new java.util.ArrayList<>(items.size());
        for (int index = 0; index < items.size(); index++) {
            Item item = items.get(index);
            boolean gradedObjective = !isOpenAnswer(item) && grades.get(index).gradable();
            errorCodes.add(gradedObjective ? errorTagger.tag(item.answerSpec(),
                    answers.get(item.questionVersionId()), grades.get(index).correct()) : null);
        }
        return new Graded(items, grades, correct, items.size(), passed, itemSkills, scores, errorCodes);
    }

    /** One score per skill of the items, in enum order; items of an unknown skill are left out. */
    private static List<PracticeSubmission.SkillScore> skillScores(List<LearningSkill> itemSkills,
                                                                  List<AnswerSpecGrader.Grade> grades) {
        Map<LearningSkill, int[]> counts = new EnumMap<>(LearningSkill.class);
        for (int index = 0; index < itemSkills.size(); index++) {
            if (itemSkills.get(index) == null) continue;
            int[] count = counts.computeIfAbsent(itemSkills.get(index), ignored -> new int[2]);
            if (grades.get(index).correct()) count[0]++;
            count[1]++;
        }
        return counts.entrySet().stream().map(entry -> new PracticeSubmission.SkillScore(entry.getKey(),
                entry.getValue()[0], entry.getValue()[1], (double) entry.getValue()[0] / entry.getValue()[1],
                PassMark.passes(entry.getValue()[0], entry.getValue()[1]))).toList();
    }

    private static LearningSkill skillOf(Section section) {
        if (section.skill() == null) return null;
        try {
            return LearningSkill.valueOf(section.skill());
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    /** An item answered by a recording, graded like an essay by someone else than the answer spec. */
    public static boolean isSpeaking(Item item) {
        return item.answerSpec() != null && "SPEAKING".equals(item.answerSpec().get("type"));
    }

    /** An item the learner answers in their own words, an essay or a recording, so the answer sheet has no entry for it. */
    public static boolean isOpenAnswer(Item item) {
        return isEssay(item) || isSpeaking(item);
    }

    public static boolean isEssay(Item item) {
        return item.answerSpec() != null && "ESSAY".equals(item.answerSpec().get("type"));
    }

    public static List<Section> orderedSections(PackageVersion version) {
        return version.sections().stream().sorted(Comparator.comparingInt(Section::sortOrder)
                .thenComparing(section -> section.sectionId().toString())).toList();
    }

    public static List<Item> orderedItems(PackageVersion version) {
        return orderedSections(version).stream().flatMap(section -> section.items().stream()
                .sorted(Comparator.comparingInt(Item::sortOrder)
                        .thenComparing(item -> item.questionVersionId().toString()))).toList();
    }

    /**
     * {@code itemSkills} is the skill of each item's section, aligned with {@code items}; {@code passed} holds when
     * every skill in {@code skillScores} passes. {@code errorCodes} is aligned with {@code items} too: the error tag of
     * a wrong objective answer, or null.
     */
    public record Graded(List<Item> items, List<AnswerSpecGrader.Grade> grades,
                         int correct, int total, boolean passed, List<LearningSkill> itemSkills,
                         List<PracticeSubmission.SkillScore> skillScores, List<String> errorCodes) {
        public double percent() { return (double) correct / total; }

        /**
         * The questions answered correctly, in set order. A question with several items is correct only when every item
         * of it is, and counts once however many items it has, so XP and its daily cap are charged per question.
         */
        public List<UUID> correctQuestionIds() {
            Map<UUID, Boolean> allCorrect = new LinkedHashMap<>();
            for (int index = 0; index < items.size(); index++) {
                allCorrect.merge(items.get(index).questionVersionId(), grades.get(index).correct(), Boolean::logicalAnd);
            }
            return allCorrect.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey).toList();
        }
    }
}
