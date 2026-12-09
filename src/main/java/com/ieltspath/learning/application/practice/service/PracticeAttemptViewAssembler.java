package com.ieltspath.learning.application.practice.service;

import com.ieltspath.learning.application.curriculum.result.LessonResult;
import com.ieltspath.learning.application.practice.result.PracticeAttemptView;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Section;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.vo.PracticeOrigin;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.ieltspath.learning.application.speaking.service.SpeakingExaminerGrades;
import com.ieltspath.learning.application.speaking.service.SpeakingPracticeBand;
import com.ieltspath.learning.application.speaking.service.SpeakingPracticeSettings;
import com.ieltspath.learning.application.speaking.service.SpeakingTestQuestions;

@Component
public class PracticeAttemptViewAssembler {
    private final WritingSubmissionRepository essays;
    private final SpeakingSubmissionRepository speaking;
    private final SpeakingPracticeSettings speakingSettings;
    private SpeakingExaminerGrades examinerGrades;
    private com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository fallbackSends;

    @org.springframework.beans.factory.annotation.Autowired
    void setFallbackSends(com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository sends) {
        this.fallbackSends = sends;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setExaminerGrades(SpeakingExaminerGrades examinerGrades) {
        this.examinerGrades = examinerGrades;
    }

    public PracticeAttemptViewAssembler(WritingSubmissionRepository essays, SpeakingSubmissionRepository speaking,
                                        SpeakingPracticeSettings speakingSettings) {
        this.essays = essays;
        this.speaking = speaking;
        this.speakingSettings = speakingSettings;
    }

    public PracticeAttemptView assemble(PracticeAttempt attempt, PackageVersion version) {
        List<Section> ordered = ItemGrading.orderedSections(version);
        boolean hasEssays = ordered.stream().flatMap(section -> section.items().stream()).anyMatch(ItemGrading::isEssay);
        Map<UUID, WritingSubmission> latest = hasEssays ? essays.latestForPractice(attempt.userId(), attempt.id())
                : Map.of();
        boolean hasRecorded = ordered.stream().flatMap(section -> section.items().stream())
                .anyMatch(SpeakingTestQuestions::isRecordedAnswer);
        SpeakingSubmission recordedAnswer = hasRecorded
                ? speaking.findLatestForAttempt(attempt.userId(), attempt.id()).orElse(null) : null;
        java.util.Set<UUID> ids = latest.values().stream().map(WritingSubmission::id)
                .collect(java.util.stream.Collectors.toSet());
        if (recordedAnswer != null) ids.add(recordedAnswer.id());
        java.util.Set<UUID> pending = fallbackSends == null ? java.util.Set.of() : fallbackSends.pendingDispatch(ids);
        List<PracticeAttemptView.Section> sections = ordered.stream().map(section -> {
            List<Item> items = section.items().stream().sorted(Comparator.comparingInt(Item::sortOrder)
                    .thenComparing(item -> item.questionVersionId().toString())).toList();
            return new PracticeAttemptView.Section(section.sectionId(), section.title(), section.skill(),
                    section.passage(), audio(section),
                    items.stream().filter(item -> !ItemGrading.isOpenAnswer(item)).map(PracticeAttemptViewAssembler::question)
                            .toList(),
                    items.stream().filter(ItemGrading::isEssay).map(item -> essay(item,
                            latest.get(item.questionVersionId()), attempt.origin() == PracticeOrigin.FREE, pending)).toList(),
                    items.stream().filter(SpeakingTestQuestions::isRecordedAnswer)
                            .map(item -> recorded(item, recordedAnswer, pending)).toList());
        }).toList();
        var first = sections.isEmpty() ? null : sections.getFirst();
        return new PracticeAttemptView(attempt.id(), attempt.packageId(), attempt.packageVersionId(),
                first == null ? null : first.passage(), first == null ? null : first.audio(),
                sections.stream().flatMap(section -> section.questions().stream()).toList(), sections);
    }

    private static PracticeAttemptView.Audio audio(Section section) {
        return section.audio() == null ? null
                : new PracticeAttemptView.Audio(section.audio().mediaUrl(), section.audio().durationSeconds());
    }

    /**
     * A question before its answer carries no hint: the hint is revealed on the submission result, after a wrong answer
     * (see {@link com.ieltspath.learning.domain.curriculum.service.LessonHintPolicy}).
     */
    private static LessonResult.Question question(Item item) {
        return new LessonResult.Question(item.questionVersionId(), item.sortOrder(), item.stem(),
                item.options() == null ? null : item.options().stream().map(option -> new LessonResult.Option(
                        option.optionKey(), option.content(), option.sortOrder())).toList(), null);
    }

    /** The band appears only once the answer is GRADED, as for essays; it passes at the item's band or the practice default. */
    private PracticeAttemptView.Recorded recorded(Item item, SpeakingSubmission submission, java.util.Set<UUID> pending) {
        Map<String, Object> spec = item.answerSpec();
        BigDecimal passBand = spec.get("passBand") instanceof Number band ? new BigDecimal(band.toString())
                : BigDecimal.valueOf(speakingSettings.passBand());
        // An answer whose examiner has graded it reads as graded, with the examiner's band, exactly like an AI-graded one;
        // until then it stays AWAITING_EXAMINER and has no band.
        SpeakingSubmission shown = submission != null && examinerGrades != null
                ? examinerGrades.gradedView(submission).orElse(submission) : submission;
        boolean graded = shown != null && shown.status() == SpeakingSubmissionStatus.GRADED;
        BigDecimal band = graded ? SpeakingPracticeBand.of(shown) : null;
        LessonResult.LatestSubmission latest = shown == null ? null : new LessonResult.LatestSubmission(
                shown.id(), shown.status().name(), band, band != null ? band.compareTo(passBand) >= 0 : null,
                !graded && (shown.canRequestExaminerFallback() || pending.contains(shown.id())));
        return new PracticeAttemptView.Recorded(item.questionVersionId(), item.sortOrder(), item.stem(),
                spec.get("durationSeconds") instanceof Number seconds ? seconds.intValue() : null, passBand, latest);
    }

    /** The newest submission's grade appears only once it is GRADED, as for lesson essays. */
    private static PracticeAttemptView.Essay essay(Item item, WritingSubmission submission, boolean review, java.util.Set<UUID> pending) {
        Map<String, Object> spec = item.answerSpec();
        LessonResult.LatestSubmission latest = submission == null ? null : new LessonResult.LatestSubmission(
                submission.id(), submission.status().name(),
                submission.status() == WritingSubmissionStatus.GRADED ? submission.overallBand() : null,
                submission.status() == WritingSubmissionStatus.GRADED ? submission.passed() : null,
                !review && (submission.canRequestExaminerFallback() || pending.contains(submission.id())));
        return new PracticeAttemptView.Essay(item.questionVersionId(), item.sortOrder(), item.stem(),
                spec.get("task") instanceof String task ? task : null,
                spec.get("minWords") instanceof Number words ? words.intValue() : null,
                spec.get("passBand") instanceof Number band ? new BigDecimal(band.toString()) : null, latest,
                item.guide(), item.images().stream()
                        .map(image -> new LessonResult.Image(image.mediaUrl(), image.altText())).toList(),
                !review || submission != null && submission.status() == WritingSubmissionStatus.GRADED
                        ? item.explanation() : null,
                spec.get("format") instanceof String format ? format : null,
                spec.get("maxWords") instanceof Number words ? words.intValue() : null,
                EssayPrompt.checklistOf(spec.get("checklist")).stream()
                        .map(entry -> new LessonResult.ChecklistCriterion(entry.code(), entry.criterion())).toList());
    }
}
