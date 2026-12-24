package com.ieltspath.learning.domain.writing.service;

import com.ieltspath.learning.domain.writing.vo.WritingGrade;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Groups the judged items of a short writing checklist by knowledge point, which is the level at which mastery evidence is
 * kept.
 */
public final class ShortChecklistRule {
    /** How a knowledge point is shown on a grade. */
    public record Label(String code, String name) {}

    /**
     * One judgment per knowledge point of the checklist, in the order the points first appear, decided by the point's
     * required items alone. Any of them FAIL gives FAIL; all of them PASS gives PASS; anything else gives NOT_ASSESSED,
     * which is no evidence. Items without a knowledge point belong to no point.
     */
    public List<WritingGrade.KnowledgeJudgment> byKnowledgePoint(List<WritingGrade.ChecklistJudgment> items,
                                                                  Map<UUID, Label> labels) {
        Map<UUID, List<WritingGrade.ChecklistJudgment>> grouped = new LinkedHashMap<>();
        for (WritingGrade.ChecklistJudgment item : items) {
            if (item.knowledgePointId() != null) {
                grouped.computeIfAbsent(item.knowledgePointId(), ignored -> new ArrayList<>()).add(item);
            }
        }
        List<WritingGrade.KnowledgeJudgment> judgments = new ArrayList<>();
        for (Map.Entry<UUID, List<WritingGrade.ChecklistJudgment>> point : grouped.entrySet()) {
            List<WritingGrade.ChecklistJudgment> required = point.getValue().stream()
                    .filter(WritingGrade.ChecklistJudgment::required).toList();
            WritingGrade.ChecklistJudgment failed = required.stream()
                    .filter(item -> item.judgment() == WritingGrade.Judgment.FAIL).findFirst().orElse(null);
            boolean allPassed = !required.isEmpty()
                    && required.stream().allMatch(item -> item.judgment() == WritingGrade.Judgment.PASS);
            WritingGrade.ChecklistJudgment shown = failed != null ? failed : allPassed ? required.getFirst() : null;
            Label label = labels.get(point.getKey());
            judgments.add(new WritingGrade.KnowledgeJudgment(point.getKey(), label == null ? null : label.code(),
                    label == null ? null : label.name(),
                    shown == null ? WritingGrade.Judgment.NOT_ASSESSED : shown.judgment(),
                    shown == null ? null : shown.excerpt(), shown == null ? null : shown.reason()));
        }
        return List.copyOf(judgments);
    }
}
