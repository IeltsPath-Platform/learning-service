package com.ieltspath.learning.application.writing.service;

import com.ieltspath.learning.application.shared.port.LearningContentClient.KnowledgePoint;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** The knowledge points of an essay's question, as an examiner's checklist shows them. */
public final class EssayTaskPoints {
    private static final Logger log = LoggerFactory.getLogger(EssayTaskPoints.class);
    /** At most this many of the question's points are asked about. */
    public static final int MAX_POINTS = 4;

    private EssayTaskPoints() {}

    /** A knowledge point of the question as the checklist shows it. */
    public record TaskPoint(UUID id, String code, String name, String description, boolean hasPracticeSet) {}

    /**
     * The question's knowledge points that will be asked about, in the question's order and without repeats. A
     * point the catalog does not know cannot be described, so it is left out. The catalog is read only
     * when the question has points.
     */
    public static List<TaskPoint> taskPoints(EssayPrompt prompt, Supplier<Map<UUID, KnowledgePoint>> catalog) {
        if (prompt == null || prompt.knowledgePointIds() == null) return List.of();
        List<UUID> ids = prompt.knowledgePointIds().stream().filter(id -> id != null)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new)).stream().toList();
        if (ids.isEmpty()) return List.of();
        Map<UUID, KnowledgePoint> known = catalog.get();
        List<TaskPoint> points = new ArrayList<>();
        for (UUID id : ids) {
            KnowledgePoint point = known.get(id);
            if (point == null || point.code() == null) {
                log.info("Question knowledge point left out of the checklist: questionVersionId={}, knowledgePointId={}",
                        prompt.questionVersionId(), id);
                continue;
            }
            points.add(new TaskPoint(id, point.code(), point.name() == null ? point.code() : point.name(),
                    point.description(), point.hasPracticeSet()));
        }
        if (points.size() > MAX_POINTS) {
            log.info("Question has {} knowledge points, only the first {} are judged: questionVersionId={}",
                    points.size(), MAX_POINTS, prompt.questionVersionId());
            return List.copyOf(points.subList(0, MAX_POINTS));
        }
        return List.copyOf(points);
    }
}
