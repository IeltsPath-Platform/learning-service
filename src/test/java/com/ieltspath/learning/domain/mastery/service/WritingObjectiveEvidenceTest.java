package com.ieltspath.learning.domain.mastery.service;

import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class WritingObjectiveEvidenceTest {
    private final UUID writing = UUID.randomUUID(), reading = UUID.randomUUID(), listening = UUID.randomUUID();
    private final UUID speaking = UUID.randomUUID(), writingTrap = UUID.randomUUID(), unknown = UUID.randomUUID();
    private final Map<UUID, LearningSkill> skills = Map.of(writing, LearningSkill.WRITING,
            reading, LearningSkill.READING, listening, LearningSkill.LISTENING, speaking, LearningSkill.SPEAKING,
            writingTrap, LearningSkill.WRITING);
    private final Set<UUID> traps = Set.of(writingTrap);

    @Test
    void dropsTheLessonExerciseEvidenceOfAWritingPoint() {
        List<KnowledgeEvidence> kept = WritingObjectiveEvidence.keep(List.of(row(writing, false)), skills, traps);

        assertThat(kept).isEmpty();
    }

    @Test
    void keepsAnErrorTrapPointEvenWhenItsSkillIsWriting() {
        KnowledgeEvidence trapRow = row(writingTrap, false);

        List<KnowledgeEvidence> kept = WritingObjectiveEvidence.keep(List.of(trapRow), skills, traps);

        assertThat(kept).containsExactly(trapRow);
    }

    @Test
    void keepsReadingListeningAndSpeakingPoints() {
        List<KnowledgeEvidence> rows = List.of(row(reading, true), row(listening, false), row(speaking, true));

        assertThat(WritingObjectiveEvidence.keep(rows, skills, traps)).containsExactlyElementsOf(rows);
    }

    @Test
    void keepsAPointTheCatalogDoesNotKnow() {
        KnowledgeEvidence unknownRow = row(unknown, true);

        assertThat(WritingObjectiveEvidence.keep(List.of(unknownRow), skills, traps)).containsExactly(unknownRow);
    }

    @Test
    void keepsTheOrderOfWhatRemainsInAMixedBatch() {
        KnowledgeEvidence first = row(reading, true), last = row(writingTrap, false);

        List<KnowledgeEvidence> kept = WritingObjectiveEvidence.keep(
                List.of(first, row(writing, true), row(writing, false), last), skills, traps);

        assertThat(kept).containsExactly(first, last);
    }

    @Test
    void anEmptyBatchStaysEmpty() {
        assertThat(WritingObjectiveEvidence.keep(List.of(), skills, traps)).isEmpty();
    }

    @Test
    void excludesOrdinaryReviewsOnlyForAWritingPointThatIsNotATrap() {
        assertThat(WritingObjectiveEvidence.excludesOrdinaryReview(writing, skills, traps)).isTrue();
        assertThat(WritingObjectiveEvidence.excludesOrdinaryReview(writingTrap, skills, traps)).isFalse();
        assertThat(WritingObjectiveEvidence.excludesOrdinaryReview(reading, skills, traps)).isFalse();
        assertThat(WritingObjectiveEvidence.excludesOrdinaryReview(unknown, skills, traps)).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = EvidenceSource.class, names = {"FREE_PRACTICE", "PRACTICE_SET", "REVIEW_SET",
            "DIAGNOSTIC_PROBE", "ASSESSMENT"})
    void keepsCorrectAndIncorrectWritingEvidenceOutsideLessonExercises(EvidenceSource source) {
        List<KnowledgeEvidence> rows = java.util.stream.Stream.of(true, false).map(correct ->
                source == EvidenceSource.ASSESSMENT
                        ? KnowledgeEvidence.assessment(writing, correct, UUID.randomUUID(), UUID.randomUUID(), 1)
                        : KnowledgeEvidence.of(writing, correct, source, UUID.randomUUID())).toList();

        assertThat(WritingObjectiveEvidence.keep(rows, skills, traps)).containsExactlyElementsOf(rows);
    }

    private static KnowledgeEvidence row(UUID knowledgePoint, boolean correct) {
        return KnowledgeEvidence.of(knowledgePoint, correct, EvidenceSource.LESSON_EXERCISE, UUID.randomUUID());
    }
}
