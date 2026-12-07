package com.ieltspath.learning.domain.mastery.service;

import com.ieltspath.learning.domain.writing.vo.FailedWritingCriterion;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.List;
import java.util.ArrayList;
import com.ieltspath.learning.domain.writing.service.WritingErrorCriteria;

/**
 * Turns one graded essay into mastery outcomes. A question knowledge point that the model judged PASS or FAIL takes that
 * judgment; one it could not assess, or that was not put to it, takes the essay's pass. Each rubric criterion that names a
 * knowledge point is evidence for that point on its own, correct when its band reaches the pass band, and wins over a
 * judgment of the same point. Judged sub knowledge points of grades made before the question's points were judged add
 * evidence independently of the essay pass mark. Two criteria on one point must both pass. A short writing grade takes
 * only the judged points: one it could not assess gets no evidence at all.
 */
public final class WritingEvidenceRule {
    /** The code of a failed point whose judgment names none. */
    static final String TASK_JUDGMENT_CODE = "TASK_KNOWLEDGE_POINT";

    /**
     * {@code correctByKnowledgePoint} lists question points first, then criterion points, then judged sub points;
     * a point appears once. {@code criterionKnowledgePoints} are points decided by a criterion band or sub judgment.
     * {@code failedCriteria} lists the mapped rubric criteria below the pass band (with their band) and then the question
     * points the grade judged FAIL (no band); never the judged sub points of an older grade.
     */
    public record Outcome(Map<UUID, Boolean> correctByKnowledgePoint, Set<UUID> criterionKnowledgePoints,
                          String dominantErrorCode, List<FailedWritingCriterion> failedCriteria) {
        public Outcome {
            correctByKnowledgePoint = Collections.unmodifiableMap(new LinkedHashMap<>(correctByKnowledgePoint));
            criterionKnowledgePoints = Set.copyOf(criterionKnowledgePoints);
            failedCriteria = List.copyOf(failedCriteria);
        }
    }

    public Outcome derive(Collection<UUID> questionKnowledgePoints, BigDecimal passBand, boolean passed,
                          WritingGrade grade) {
        Map<UUID, Boolean> correct = new LinkedHashMap<>();
        // A short writing grade (it alone has a checklist) is evidence only for the points it actually assessed: a point
        // it could not assess is not credited or charged with the pass of the whole answer.
        boolean shortWriting = grade != null && !grade.checklist().isEmpty();
        for (UUID kp : questionKnowledgePoints) {
            if (kp != null && !shortWriting) correct.putIfAbsent(kp, passed);
        }
        Set<UUID> decidedByCriteria = new LinkedHashSet<>();
        List<FailedWritingCriterion> failedCriteria = new ArrayList<>();
        if (passBand != null && grade != null && grade.criteria() != null) {
            for (WritingGrade.Criterion criterion : grade.criteria()) {
                if (criterion == null || criterion.knowledgePointId() == null || criterion.band() == null) continue;
                boolean reached = criterion.band().compareTo(passBand) >= 0;
                UUID kp = criterion.knowledgePointId();
                if (!reached && criterion.code() != null) {
                    // The review practises the point of the error this criterion's essay made most, when it has one.
                    failedCriteria.add(new FailedWritingCriterion(kp,
                            "DEMO_WRITING_CRITERION_" + criterion.code(), criterion.band())
                            .withReviewPoints(WritingErrorCriteria.reviewPoints(grade.corrections(), criterion.code())));
                }
                if (decidedByCriteria.add(kp)) correct.put(kp, reached);
                else correct.put(kp, correct.get(kp) && reached);
            }
        }
        Set<UUID> decidedByJudgments = new LinkedHashSet<>();
        if (grade != null && grade.criteria() != null) {
            for (WritingGrade.Criterion criterion : grade.criteria()) {
                if (criterion == null || criterion.knowledgePointJudgments() == null) continue;
                for (WritingGrade.KnowledgeJudgment judgment : criterion.knowledgePointJudgments()) {
                    if (judgment == null || judgment.knowledgePointId() == null
                            || judgment.judgment() == WritingGrade.Judgment.NOT_ASSESSED) continue;
                    UUID kp = judgment.knowledgePointId();
                    if (decidedByCriteria.contains(kp)) continue;
                    boolean right = judgment.judgment() == WritingGrade.Judgment.PASS;
                    if (decidedByJudgments.add(kp)) correct.put(kp, right);
                    else correct.put(kp, correct.get(kp) && right);
                }
            }
        }
        // The question's own points: a judgment overrides the essay's pass. It is not a criterion result, so it does not
        // join the points that criterion evidence alone decides.
        Set<UUID> judgedFailed = new LinkedHashSet<>();
        if (grade != null) {
            for (WritingGrade.KnowledgeJudgment judgment : grade.taskKnowledgePointJudgments()) {
                if (judgment == null || judgment.knowledgePointId() == null
                        || judgment.judgment() == WritingGrade.Judgment.NOT_ASSESSED) continue;
                UUID kp = judgment.knowledgePointId();
                if (decidedByCriteria.contains(kp) || decidedByJudgments.contains(kp)) continue;
                boolean right = judgment.judgment() == WritingGrade.Judgment.PASS;
                correct.put(kp, right);
                // A point the grade judged FAIL is weak whether or not the answer has bands; the review can practise it.
                if (!right && judgedFailed.add(kp)) {
                    failedCriteria.add(FailedWritingCriterion.judgedFail(kp,
                            judgment.code() == null || judgment.code().isBlank() ? TASK_JUDGMENT_CODE : judgment.code()));
                }
            }
        }
        Set<UUID> decidedPoints = new LinkedHashSet<>(decidedByCriteria);
        decidedPoints.addAll(decidedByJudgments);
        return new Outcome(correct, decidedPoints, dominantErrorCode(grade), failedCriteria);
    }

    /** The most frequent error code of the corrections; a tie goes to the alphabetically first code. */
    static String dominantErrorCode(WritingGrade grade) {
        if (grade == null || grade.corrections() == null) return null;
        Map<String, Integer> counts = new TreeMap<>();
        for (WritingGrade.Correction correction : grade.corrections()) {
            if (correction == null || correction.suggestionOnly() || correction.errorCode() == null
                    || correction.errorCode().isBlank()) continue;
            counts.merge(correction.errorCode(), 1, Integer::sum);
        }
        String best = null;
        int bestCount = 0;
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (entry.getValue() > bestCount) {
                best = entry.getKey();
                bestCount = entry.getValue();
            }
        }
        return best;
    }
}
