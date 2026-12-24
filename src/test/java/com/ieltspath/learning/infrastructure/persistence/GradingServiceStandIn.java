package com.ieltspath.learning.infrastructure.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.ErrorType;
import com.ieltspath.learning.application.shared.port.LearningContentClient.KnowledgePoint;
import com.ieltspath.learning.application.writing.usecase.ApplyWritingGradeUseCase;
import com.ieltspath.learning.application.writing.usecase.ApplyWritingGradeUseCase.Answer;
import com.ieltspath.learning.application.writing.usecase.SendEssaysForGradingUseCase;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.service.ShortChecklistRule;
import com.ieltspath.learning.domain.writing.service.WritingScore;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Plays grading-service for the tests of what learners see: it takes the essays Learning sent and answers them at once,
 * without a broker. An answer is written as short JSON ({@code criteria}, {@code corrections}, {@code judgments},
 * {@code focus}); the last one repeats. Import it with {@code @Import}.
 */
@TestComponent
public class GradingServiceStandIn {
    static final String PROMPT_VERSION = "IELTS_WRITING@1+tplv3";
    static final String SHORT_PROMPT_VERSION = "SHORT_CHECKLIST@1+tplshort-v1";
    private static final String JUDGMENT_VERSION = "kpj3";

    private final SendEssaysForGradingUseCase send;
    private final ApplyWritingGradeUseCase apply;
    private final LearningContentClient content;
    private final WritingSubmissionRepository essays;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper();
    private final List<String> replies = new ArrayList<>();
    private String failure;
    private int asked;

    public GradingServiceStandIn(SendEssaysForGradingUseCase send, ApplyWritingGradeUseCase apply,
                                 LearningContentClient content, WritingSubmissionRepository essays,
                                 JdbcTemplate jdbc) {
        this.send = send;
        this.apply = apply;
        this.content = content;
        this.essays = essays;
        this.jdbc = jdbc;
    }

    public void reset() {
        replies.clear();
        failure = null;
        asked = 0;
    }

    public void replies(String first, String... rest) {
        failure = null;
        replies.clear();
        replies.add(first);
        replies.addAll(List.of(rest));
    }

    public void fails(String code) {
        failure = code;
    }

    /** How many essays were graded or refused since the last {@link #reset} or {@link #forgetAsked}. */
    public int asked() {
        return asked;
    }

    public void forgetAsked() {
        asked = 0;
    }

    /** Sends the essays that wait and answers every request still open; returns how many were answered. */
    public int gradeDue() {
        send.execute(10);
        List<UUID> open = jdbc.queryForList("SELECT id FROM writing_grading_requests WHERE finished_at IS NULL "
                + "ORDER BY sent_at, id", UUID.class);
        open.forEach(this::answer);
        return open.size();
    }

    private void answer(UUID request) {
        asked++;
        if (failure != null) {
            apply.execute(Answer.failed(request, failure));
            return;
        }
        if (replies.isEmpty()) throw new IllegalStateException("No answer was prepared for an essay that was sent");
        String reply = replies.size() > 1 ? replies.removeFirst() : replies.getFirst();
        try {
            EssayPrompt prompt = promptOf(request);
            JsonNode body = json.readTree(reply);
            apply.execute(prompt.shortPrompt() ? new Answer(request, shortGrade(body, prompt), SHORT_PROMPT_VERSION, null)
                    : new Answer(request, grade(body), PROMPT_VERSION, null));
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }

    private EssayPrompt promptOf(UUID request) {
        return jdbc.queryForObject("SELECT submission_id, user_id FROM writing_grading_requests WHERE id = ?",
                (row, number) -> essays.findOwned(row.getObject(1, UUID.class), row.getObject(2, UUID.class))
                        .orElseThrow().prompt(), request);
    }

    /** A checklist grade: no criteria and no band, one judgment per item and per knowledge point. */
    private static WritingGrade shortGrade(JsonNode reply, EssayPrompt prompt) {
        List<WritingGrade.ChecklistJudgment> items = new ArrayList<>();
        for (EssayPrompt.ChecklistItem item : prompt.checklist()) {
            for (JsonNode judged : reply.path("judgments")) {
                if (!item.code().equals(judged.path("code").asText())) continue;
                items.add(new WritingGrade.ChecklistJudgment(item.code(), item.knowledgePointId(),
                        WritingGrade.Judgment.valueOf(judged.path("judgment").asText()), judged.path("excerpt").asText(),
                        judged.path("reason").asText(), null, item.required()));
            }
        }
        return new WritingGrade(List.of(), List.of(), reply.path("summary").asText(), null, List.of(), "chk1", "model",
                List.of(), List.of(), List.of(), null, null, new ShortChecklistRule().byKnowledgePoint(items, Map.of()),
                items, reply.path("rewrite").asText());
    }

    private WritingGrade grade(JsonNode reply) {
        String task = "TA".equals(reply.at("/criteria/0/code").asText()) ? "TASK_1" : "TASK_2";
        var rubric = content.getActiveRubric(task).criteria();
        List<WritingGrade.Criterion> criteria = new ArrayList<>();
        for (JsonNode item : reply.path("criteria")) {
            String code = item.path("code").asText();
            UUID point = rubric.stream().filter(criterion -> criterion.code().equals(code))
                    .findFirst().map(LearningContentClient.RubricCriterion::knowledgePointId).orElse(null);
            criteria.add(new WritingGrade.Criterion(code, item.path("band").decimalValue().setScale(1), List.of(),
                    List.of(item.path("comment").asText("i")), point, List.of(), List.of(), null, null));
        }
        List<WritingGrade.Correction> corrections = new ArrayList<>();
        for (JsonNode item : reply.path("corrections")) corrections.add(correction(item));
        List<WritingGrade.KnowledgeJudgment> judgments = new ArrayList<>();
        List<WritingGrade.StudyPoint> studyPoints = new ArrayList<>();
        for (JsonNode item : reply.path("judgments")) {
            KnowledgePoint point = point(item.path("code").asText());
            var judgment = WritingGrade.Judgment.valueOf(item.path("judgment").asText());
            boolean assessed = judgment != WritingGrade.Judgment.NOT_ASSESSED;
            judgments.add(new WritingGrade.KnowledgeJudgment(point.id(), point.code(), point.name(), judgment,
                    assessed ? item.path("excerpt").asText() : null, assessed ? item.path("reason").asText() : null));
            if (judgment == WritingGrade.Judgment.FAIL) {
                studyPoints.add(new WritingGrade.StudyPoint(WritingGrade.StudyPoint.KNOWLEDGE_POINT, null, null,
                        point.id(), point.code(), point.name(), point.name(), item.path("reason").asText(),
                        item.path("excerpt").asText(), point.id()));
            }
        }
        for (JsonNode focus : reply.path("focus")) {
            String[] parts = focus.asText().split(": ", 2);
            studyPoints.add(new WritingGrade.StudyPoint(WritingGrade.StudyPoint.AI, null, null, null, null, null,
                    parts[0], parts[1], null, null));
        }
        return new WritingGrade(criteria, corrections, reply.path("summary").asText(),
                WritingScore.overallBand(criteria.stream().map(WritingGrade.Criterion::band).toList()), studyPoints,
                judgments.isEmpty() ? null : JUDGMENT_VERSION, "model", List.of(), List.of(), List.of(), null, null,
                judgments);
    }

    private WritingGrade.Correction correction(JsonNode item) {
        String code = item.path("errorCode").asText();
        ErrorType error = content.activeErrorTypes("WRITING").stream().filter(type -> type.code().equals(code))
                .findFirst().orElseThrow();
        return new WritingGrade.Correction(item.path("excerpt").asText(), item.path("suggestion").asText(),
                error.category(), code, error.name(), error.fixHint(), error.severity(), error.knowledgePointId(), null,
                null, WritingGrade.Correction.ERROR, null);
    }

    private KnowledgePoint point(String code) {
        return content.getTopicSequence().stream().flatMap(topic -> topic.knowledgePoints().stream())
                .filter(point -> code.equals(point.code())).findFirst().orElseThrow();
    }
}
