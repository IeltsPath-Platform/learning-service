package com.ieltspath.learning.domain.mastery.service;

import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WritingEvidenceRuleTest {
    private static final BigDecimal PASS = new BigDecimal("6.0");
    private static final UUID QUESTION_KP = UUID.randomUUID();
    private static final UUID TR = UUID.randomUUID();
    private static final UUID CC = UUID.randomUUID();
    private static final UUID LR = UUID.randomUUID();
    private static final UUID GRA = UUID.randomUUID();

    private final WritingEvidenceRule rule = new WritingEvidenceRule();

    @Test
    void failedCriteriaKeepBandsWithoutIncludingFailedSubPoints() {
        UUID subPoint = UUID.randomUUID();
        var lr = criterion("LR", "5.0", LR).withKnowledgePointJudgments(
                List.of(judgment(subPoint, WritingGrade.Judgment.FAIL)));
        var outcome = rule.derive(List.of(LR), new BigDecimal("5.5"), true,
                grade(List.of(criterion("TA", "5.5", TR), criterion("CC", "6.0", CC), lr,
                        criterion("GRA", "4.5", GRA)), List.of()));

        assertEquals(List.of(LR, GRA), outcome.failedCriteria().stream().map(c -> c.knowledgePointId()).toList());
        assertEquals(List.of(new BigDecimal("5.0"), new BigDecimal("4.5")),
                outcome.failedCriteria().stream().map(c -> c.band()).toList());
        assertFalse(outcome.correctByKnowledgePoint().get(LR));
        assertFalse(outcome.correctByKnowledgePoint().get(subPoint));
        assertTrue(outcome.correctByKnowledgePoint().get(TR));
    }

    @Test
    void noPassBandOrNoFailedCriterionGivesNoCriterionReviewCandidate() {
        var grade = grade(List.of(criterion("LR", "5.5", LR)), List.of());
        assertTrue(rule.derive(List.of(), new BigDecimal("5.5"), true, grade).failedCriteria().isEmpty());
        assertTrue(rule.derive(List.of(), null, false, grade).failedCriteria().isEmpty());
    }

    private static WritingGrade.Criterion criterion(String code, String band, UUID point) {
        return new WritingGrade.Criterion(code, new BigDecimal(band), List.of(), List.of(), point);
    }

    private static WritingGrade.KnowledgeJudgment judgment(UUID point, WritingGrade.Judgment judgment) {
        return new WritingGrade.KnowledgeJudgment(point, "SUB", "Sub point", judgment, "excerpt", "reason");
    }

    private static WritingGrade grade(List<WritingGrade.Criterion> criteria, List<WritingGrade.Correction> corrections) {
        return new WritingGrade(criteria, corrections, "ok", new BigDecimal("6.0"));
    }

    private static WritingGrade.Correction correction(String errorCode) {
        return new WritingGrade.Correction("excerpt", "fix", "GRAMMAR", errorCode);
    }

    /** A catch-all code has no knowledge point, so it adds no evidence: the knowledge point decisions stay the same. */
    @Test
    void aCatchAllCorrectionAddsNoKnowledgePointEvidence() {
        UUID point = UUID.randomUUID();
        List<WritingGrade.Criterion> criteria = List.of(criterion("TR", "6.5", TR), criterion("CC", "5.5", CC),
                criterion("LR", "6.0", LR), criterion("GRA", "5.0", GRA));

        var withoutCorrections = rule.derive(List.of(point), new BigDecimal("5.5"), true, grade(criteria, List.of()));
        var withCatchAll = rule.derive(List.of(point), new BigDecimal("5.5"), true,
                grade(criteria, List.of(correction("GRAMMAR_OTHER"))));

        assertEquals(withoutCorrections.correctByKnowledgePoint(), withCatchAll.correctByKnowledgePoint());
        assertEquals(withoutCorrections.criterionKnowledgePoints(), withCatchAll.criterionKnowledgePoints());
    }

    @Test
    void eachCriterionIsCorrectAtOrAboveThePassBandAndTheQuestionPointTakesThePass() {
        WritingGrade grade = grade(List.of(criterion("TR", "6.5", TR), criterion("CC", "5.5", CC),
                criterion("LR", "6.0", LR), criterion("GRA", "5.0", GRA)), List.of());

        WritingEvidenceRule.Outcome outcome = rule.derive(List.of(QUESTION_KP), PASS, true, grade);

        assertEquals(Map.of(QUESTION_KP, true, TR, true, CC, false, LR, true, GRA, false),
                outcome.correctByKnowledgePoint());
        assertEquals(List.of(QUESTION_KP, TR, CC, LR, GRA), List.copyOf(outcome.correctByKnowledgePoint().keySet()));
        assertEquals(Set.of(TR, CC, LR, GRA), outcome.criterionKnowledgePoints());
    }

    @Test
    void aFailedEssayStillGivesCriteriaTheirOwnResult() {
        WritingGrade grade = grade(List.of(criterion("TR", "6.5", TR), criterion("CC", "6.0", CC)), List.of());

        WritingEvidenceRule.Outcome outcome = rule.derive(List.of(QUESTION_KP), PASS, false, grade);

        assertFalse(outcome.correctByKnowledgePoint().get(QUESTION_KP));
        assertTrue(outcome.correctByKnowledgePoint().get(TR));
        assertTrue(outcome.correctByKnowledgePoint().get(CC));
    }

    @Test
    void aCriterionOnTheQuestionPointTakesTheCriterionResult() {
        WritingGrade grade = grade(List.of(criterion("CC", "5.5", QUESTION_KP)), List.of());

        WritingEvidenceRule.Outcome outcome = rule.derive(List.of(QUESTION_KP), PASS, true, grade);

        assertEquals(Map.of(QUESTION_KP, false), outcome.correctByKnowledgePoint());
        assertEquals(Set.of(QUESTION_KP), outcome.criterionKnowledgePoints());
    }

    @Test
    void twoCriteriaOnOnePointMustBothReachThePassBand() {
        WritingGrade grade = grade(List.of(criterion("LR", "6.5", LR), criterion("GRA", "5.0", LR)), List.of());

        WritingEvidenceRule.Outcome outcome = rule.derive(List.of(QUESTION_KP), PASS, true, grade);

        assertFalse(outcome.correctByKnowledgePoint().get(LR));
    }

    @Test
    void aCriterionWithoutAPointIsIgnored() {
        WritingGrade grade = grade(List.of(criterion("TR", "3.0", null), criterion("CC", "7.0", CC)), List.of());

        WritingEvidenceRule.Outcome outcome = rule.derive(List.of(QUESTION_KP), PASS, true, grade);

        assertEquals(Map.of(QUESTION_KP, true, CC, true), outcome.correctByKnowledgePoint());
        assertEquals(Set.of(CC), outcome.criterionKnowledgePoints());
    }

    @Test
    void aGradeStoredBeforeTheMappingLeavesOnlyTheQuestionPoints() {
        WritingGrade grade = grade(List.of(new WritingGrade.Criterion("TR", new BigDecimal("3.0"), List.of(), List.of())),
                List.of());

        WritingEvidenceRule.Outcome outcome = rule.derive(List.of(QUESTION_KP), PASS, true, grade);

        assertEquals(Map.of(QUESTION_KP, true), outcome.correctByKnowledgePoint());
        assertTrue(outcome.criterionKnowledgePoints().isEmpty());
    }

    @Test
    void aFailedSubPointIsWrongAndAPassedOneIsRight() {
        var cc = new WritingGrade.Criterion("CC", new BigDecimal("6.0"), List.of(), List.of(), CC, List.of(
                judgment(TR, WritingGrade.Judgment.FAIL), judgment(LR, WritingGrade.Judgment.PASS)));
        var outcome = rule.derive(List.of(), PASS, true, grade(List.of(cc), List.of()));

        assertEquals(Map.of(CC, true, TR, false, LR, true), outcome.correctByKnowledgePoint());
        assertEquals(Set.of(CC, TR, LR), outcome.criterionKnowledgePoints());
    }

    @Test
    void aNotAssessedSubPointIsAbsent() {
        var cc = new WritingGrade.Criterion("CC", new BigDecimal("6.0"), List.of(), List.of(), CC,
                List.of(judgment(TR, WritingGrade.Judgment.NOT_ASSESSED)));
        var outcome = rule.derive(List.of(), PASS, true, grade(List.of(cc), List.of()));
        assertFalse(outcome.correctByKnowledgePoint().containsKey(TR));
        assertEquals(Set.of(CC), outcome.criterionKnowledgePoints());
    }

    @Test
    void aSubPointOverridesTheQuestionPoint() {
        var cc = new WritingGrade.Criterion("CC", new BigDecimal("6.0"), List.of(), List.of(), CC,
                List.of(judgment(QUESTION_KP, WritingGrade.Judgment.FAIL)));
        var outcome = rule.derive(List.of(QUESTION_KP), PASS, true, grade(List.of(cc), List.of()));
        assertEquals(Map.of(QUESTION_KP, false, CC, true), outcome.correctByKnowledgePoint());
        assertEquals(List.of(QUESTION_KP, CC), List.copyOf(outcome.correctByKnowledgePoint().keySet()));
    }

    @Test
    void aCriterionBandWinsOverASubPointJudgment() {
        var cc = new WritingGrade.Criterion("CC", new BigDecimal("6.5"), List.of(), List.of(), CC,
                List.of(judgment(CC, WritingGrade.Judgment.FAIL)));
        var outcome = rule.derive(List.of(), PASS, true, grade(List.of(cc), List.of()));
        assertTrue(outcome.correctByKnowledgePoint().get(CC));
    }

    @Test
    void subPointsAreCriterionKnowledgePointsSoTheyEarnNoMilestone() {
        var cc = new WritingGrade.Criterion("CC", new BigDecimal("6.0"), List.of(), List.of(), CC,
                List.of(judgment(TR, WritingGrade.Judgment.PASS)));
        var outcome = rule.derive(List.of(), PASS, true, grade(List.of(cc), List.of()));
        assertEquals(Set.of(CC, TR), outcome.criterionKnowledgePoints());
    }

    @Test
    void judgmentsCountEvenWithoutAPassBand() {
        var cc = new WritingGrade.Criterion("CC", new BigDecimal("6.0"), List.of(), List.of(), CC,
                List.of(judgment(TR, WritingGrade.Judgment.FAIL)));
        var outcome = rule.derive(List.of(), null, false, grade(List.of(cc), List.of()));
        assertEquals(Map.of(TR, false), outcome.correctByKnowledgePoint());
        assertEquals(Set.of(TR), outcome.criterionKnowledgePoints());
    }

    @Test
    void noPassBandMeansCriteriaAreNotJudged() {
        WritingGrade grade = grade(List.of(criterion("TR", "3.0", TR)), List.of());

        WritingEvidenceRule.Outcome outcome = rule.derive(List.of(QUESTION_KP), null, true, grade);

        assertEquals(Map.of(QUESTION_KP, true), outcome.correctByKnowledgePoint());
    }

    @Test
    void noGradeLeavesOnlyTheQuestionPointsAndNoErrorCode() {
        WritingEvidenceRule.Outcome outcome = rule.derive(List.of(QUESTION_KP, QUESTION_KP), PASS, true, null);

        assertEquals(Map.of(QUESTION_KP, true), outcome.correctByKnowledgePoint());
        assertNull(outcome.dominantErrorCode());
    }

    @Test
    void theMostFrequentErrorCodeWinsAndTiesGoAlphabetically() {
        assertEquals("GRAMMAR", WritingEvidenceRule.dominantErrorCode(
                grade(List.of(), List.of(correction("VOCAB"), correction("GRAMMAR"), correction("GRAMMAR")))));
        assertEquals("GRAMMAR", WritingEvidenceRule.dominantErrorCode(
                grade(List.of(), List.of(correction("VOCAB"), correction("GRAMMAR")))));
    }

    @Test
    void blankAndMissingErrorCodesAreSkippedAndNoCorrectionsGiveNull() {
        assertEquals("VOCAB", WritingEvidenceRule.dominantErrorCode(
                grade(List.of(), List.of(correction(null), correction(" "), correction("VOCAB")))));
        assertNull(WritingEvidenceRule.dominantErrorCode(grade(List.of(), List.of())));
        assertNull(WritingEvidenceRule.dominantErrorCode(grade(List.of(), List.of(correction(null)))));
    }

    private static WritingGrade withTaskJudgments(WritingGrade grade, WritingGrade.KnowledgeJudgment... judgments) {
        return grade.withTaskKnowledgePointJudgments(List.of(judgments), grade.studyPoints(), "kpj3");
    }

    private static WritingGrade.KnowledgeJudgment taskJudgment(UUID point, WritingGrade.Judgment value) {
        return new WritingGrade.KnowledgeJudgment(point, "TASK", "Task point", value, "excerpt", "reason");
    }

    @Test
    void aPassedQuestionPointIsCorrectEvenWhenTheEssayFailed() {
        var grade = withTaskJudgments(grade(List.of(), List.of()), taskJudgment(QUESTION_KP, WritingGrade.Judgment.PASS));

        assertTrue(rule.derive(List.of(QUESTION_KP), PASS, false, grade).correctByKnowledgePoint().get(QUESTION_KP));
    }

    @Test
    void aFailedQuestionPointIsWrongEvenWhenTheEssayPassed() {
        var grade = withTaskJudgments(grade(List.of(), List.of()), taskJudgment(QUESTION_KP, WritingGrade.Judgment.FAIL));

        assertFalse(rule.derive(List.of(QUESTION_KP), PASS, true, grade).correctByKnowledgePoint().get(QUESTION_KP));
    }

    private static WritingGrade shortGrade(WritingGrade.KnowledgeJudgment... judgments) {
        var item = new WritingGrade.ChecklistJudgment("OV", QUESTION_KP, WritingGrade.Judgment.NOT_ASSESSED, null, null,
                null);
        return new WritingGrade(List.of(), List.of(), "ok", null).withTaskKnowledgePointJudgments(List.of(judgments),
                List.of(), "chk1").withChecklist(List.of(item), "A rewrite.");
    }

    @Test
    void aShortAnswerPointThatWasNotAssessedGetsNoEvidenceWhateverTheAnswerResult() {
        var grade = shortGrade(taskJudgment(QUESTION_KP, WritingGrade.Judgment.NOT_ASSESSED));

        assertTrue(rule.derive(List.of(QUESTION_KP), null, true, grade).correctByKnowledgePoint().isEmpty());
        assertTrue(rule.derive(List.of(QUESTION_KP), null, false, grade).correctByKnowledgePoint().isEmpty());
    }

    @Test
    void aShortAnswerQuestionPointNotOnTheChecklistGetsNoEvidenceEither() {
        UUID notOnChecklist = UUID.randomUUID();
        var grade = shortGrade(taskJudgment(QUESTION_KP, WritingGrade.Judgment.PASS));

        var outcome = rule.derive(List.of(QUESTION_KP, notOnChecklist), null, true, grade);

        assertEquals(Map.of(QUESTION_KP, true), outcome.correctByKnowledgePoint());
        assertTrue(outcome.criterionKnowledgePoints().isEmpty());
        assertTrue(outcome.failedCriteria().isEmpty());
    }

    @Test
    void aShortAnswerPointTakesItsOwnJudgmentNotTheAnswerResult() {
        var grade = shortGrade(taskJudgment(QUESTION_KP, WritingGrade.Judgment.FAIL));

        assertFalse(rule.derive(List.of(QUESTION_KP), null, true, grade).correctByKnowledgePoint().get(QUESTION_KP));
    }

    @Test
    void aQuestionPointTheModelDidNotAssessTakesTheEssayResult() {
        var grade = withTaskJudgments(grade(List.of(), List.of()),
                taskJudgment(QUESTION_KP, WritingGrade.Judgment.NOT_ASSESSED));

        assertTrue(rule.derive(List.of(QUESTION_KP), PASS, true, grade).correctByKnowledgePoint().get(QUESTION_KP));
        assertFalse(rule.derive(List.of(QUESTION_KP), PASS, false, grade).correctByKnowledgePoint().get(QUESTION_KP));
    }

    @Test
    void aQuestionPointThatWasNotPutToTheModelTakesTheEssayResult() {
        UUID notAsked = UUID.randomUUID();
        var grade = withTaskJudgments(grade(List.of(), List.of()), taskJudgment(QUESTION_KP, WritingGrade.Judgment.PASS));

        var outcome = rule.derive(List.of(QUESTION_KP, notAsked), PASS, false, grade);

        assertTrue(outcome.correctByKnowledgePoint().get(QUESTION_KP));
        assertFalse(outcome.correctByKnowledgePoint().get(notAsked));
    }

    @Test
    void aCriterionPointWinsOverAJudgmentOfTheSamePoint() {
        var grade = withTaskJudgments(grade(List.of(criterion("CC", "5.0", CC)), List.of()),
                taskJudgment(CC, WritingGrade.Judgment.PASS));

        var outcome = rule.derive(List.of(CC), PASS, true, grade);

        assertFalse(outcome.correctByKnowledgePoint().get(CC), "band 5.0 is below the pass band");
    }

    @Test
    void aQuestionPointJudgmentIsNotACriterionResult() {
        var grade = withTaskJudgments(grade(List.of(), List.of()), taskJudgment(QUESTION_KP, WritingGrade.Judgment.FAIL));

        assertTrue(rule.derive(List.of(QUESTION_KP), PASS, true, grade).criterionKnowledgePoints().isEmpty());
    }

    @Test
    void aGradeOfTheOlderKindStillDecidesItsSubPointsByCriterion() {
        UUID subPoint = UUID.randomUUID();
        var cc = criterion("CC", "6.0", CC).withKnowledgePointJudgments(
                List.of(judgment(subPoint, WritingGrade.Judgment.FAIL)));

        var outcome = rule.derive(List.of(QUESTION_KP), PASS, true, grade(List.of(cc), List.of()));

        assertFalse(outcome.correctByKnowledgePoint().get(subPoint));
        assertTrue(outcome.criterionKnowledgePoints().contains(subPoint));
    }

    @Test
    void aShortAnswerPointJudgedFailIsAWeakPointWithoutABand() {
        var grade = shortGrade(taskJudgment(QUESTION_KP, WritingGrade.Judgment.FAIL));

        var failed = rule.derive(List.of(QUESTION_KP), null, false, grade).failedCriteria();

        assertEquals(1, failed.size());
        assertEquals(QUESTION_KP, failed.getFirst().knowledgePointId());
        assertEquals("TASK", failed.getFirst().code());
        assertNull(failed.getFirst().band());
    }

    @Test
    void aPassedOrUnassessedJudgmentAddsNoWeakPoint() {
        var passed = shortGrade(taskJudgment(QUESTION_KP, WritingGrade.Judgment.PASS));
        var unassessed = shortGrade(taskJudgment(QUESTION_KP, WritingGrade.Judgment.NOT_ASSESSED));

        assertTrue(rule.derive(List.of(QUESTION_KP), null, true, passed).failedCriteria().isEmpty());
        assertTrue(rule.derive(List.of(QUESTION_KP), null, false, unassessed).failedCriteria().isEmpty());
    }

    @Test
    void aFailedJudgmentWithoutACodeUsesTheTaskCode() {
        var nameless = new WritingGrade.KnowledgeJudgment(QUESTION_KP, null, "Task point", WritingGrade.Judgment.FAIL,
                "excerpt", "reason");
        var grade = withTaskJudgments(grade(List.of(), List.of()), nameless);

        var failed = rule.derive(List.of(QUESTION_KP), PASS, true, grade).failedCriteria();

        assertEquals(List.of(WritingEvidenceRule.TASK_JUDGMENT_CODE), failed.stream().map(f -> f.code()).toList());
    }

    @Test
    void aPointAlreadyFailedByItsCriterionBandIsNotListedTwice() {
        var grade = withTaskJudgments(grade(List.of(criterion("CC", "5.0", CC)), List.of()),
                taskJudgment(CC, WritingGrade.Judgment.FAIL));

        var failed = rule.derive(List.of(CC), PASS, false, grade).failedCriteria();

        assertEquals(1, failed.size());
        assertEquals(new BigDecimal("5.0"), failed.getFirst().band());
    }

    @Test
    void aFailedCriterionCarriesThePointsOfItsOwnErrorsOnly() {
        UUID words = UUID.randomUUID(), articles = UUID.randomUUID();
        var corrections = List.of(
                new WritingGrade.Correction("x", "y", "VOCABULARY", "WORD_CHOICE", "n", "", 2, words, null, null, "ERROR"),
                new WritingGrade.Correction("x", "y", "GRAMMAR", "ARTICLE", "n", "", 2, articles, null, null, "ERROR"));

        var outcome = rule.derive(List.of(), new BigDecimal("5.5"), false,
                grade(List.of(criterion("LR", "5.0", LR), criterion("GRA", "6.0", GRA)), corrections));

        assertEquals(1, outcome.failedCriteria().size());
        assertEquals(List.of(words), outcome.failedCriteria().getFirst().reviewPoints());
    }
}
