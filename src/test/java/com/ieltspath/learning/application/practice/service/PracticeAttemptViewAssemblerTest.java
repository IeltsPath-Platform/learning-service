package com.ieltspath.learning.application.practice.service;

import com.ieltspath.learning.application.practice.result.PracticeAttemptView;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.speaking.service.SpeakingSettingsFixture;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Section;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PracticeAttemptViewAssemblerTest {
    private static final String SAMPLE = "Introduction.\n\nOverview.\n\nBody one.\n\nBody two.";

    private final WritingSubmissionRepository essays = mock(WritingSubmissionRepository.class);
    private final com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository speaking =
            mock(com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository.class);
    private final PracticeAttemptViewAssembler assembler = new PracticeAttemptViewAssembler(essays, speaking,
            SpeakingSettingsFixture.enabled());

    private PracticeAttemptView.Essay openEssay(String explanation) {
        Item essay = new Item(UUID.randomUUID(), 1, "Describe the chart.", null,
                Map.of("type", "ESSAY", "task", "TASK_1", "minWords", 150, "passBand", 5.5,
                        "chartFacts", "private chart figures"),
                explanation, "A hint.", BigDecimal.ONE, List.of());
        PackageVersion version = new PackageVersion(UUID.randomUUID(), UUID.randomUUID(), "PRACTICE_SET",
                UUID.randomUUID(), Map.of(),
                List.of(new Section(UUID.randomUUID(), "Writing", "WRITING", null, 1, null, List.of(essay))));
        PracticeAttempt attempt = PracticeAttempt.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                LearningSkill.WRITING, version.packageId(), version.packageVersionId(), Instant.now(), Instant.now(),
                UUID.randomUUID(), null);
        when(essays.latestForPractice(any(), any())).thenReturn(Map.of());
        return assembler.assemble(attempt, version).sections().getFirst().essays().getFirst();
    }

    @Test
    void anEssayOffersItsSampleAnswerBeforeAnySubmission() {
        PracticeAttemptView.Essay essay = openEssay(SAMPLE);

        assertThat(essay.sampleAnswer()).isEqualTo(SAMPLE);
        assertThat(essay.latestSubmission()).isNull();
    }

    @Test
    void aWritingReviewRevealsItsSampleOnlyAfterGrading() {
        Item item = new Item(UUID.randomUUID(), 1, "Write a sentence.", null,
                Map.of("type", "ESSAY", "task", "SHORT"), SAMPLE, null, BigDecimal.ONE, List.of());
        PackageVersion version = new PackageVersion(UUID.randomUUID(), UUID.randomUUID(), "PRACTICE_SET",
                UUID.randomUUID(), Map.of(),
                List.of(new Section(UUID.randomUUID(), "Writing", "WRITING", null, 1, null, List.of(item))));
        PracticeAttempt attempt = PracticeAttempt.startFree(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                java.util.Set.of(LearningSkill.WRITING), version.packageId(), version.packageVersionId(), Instant.now());

        when(essays.latestForPractice(any(), any())).thenReturn(Map.of());
        assertThat(assembler.assemble(attempt, version).sections().getFirst().essays().getFirst().sampleAnswer()).isNull();

        WritingSubmission submission = mock(WritingSubmission.class);
        when(submission.id()).thenReturn(UUID.randomUUID());
        when(submission.status()).thenReturn(WritingSubmissionStatus.PAYMENT_PENDING);
        when(essays.latestForPractice(any(), any())).thenReturn(Map.of(item.questionVersionId(), submission));
        assertThat(assembler.assemble(attempt, version).sections().getFirst().essays().getFirst().sampleAnswer()).isNull();

        when(submission.status()).thenReturn(WritingSubmissionStatus.GRADED);
        assertThat(assembler.assemble(attempt, version).sections().getFirst().essays().getFirst().sampleAnswer()).isEqualTo(SAMPLE);
    }

    @Test
    void theViewNeverCarriesTheAnswerSpec() {
        assertThat(openEssay(SAMPLE).toString()).doesNotContain("private chart figures");
    }

    private PracticeAttemptView.Essay essayWithSpec(Map<String, Object> spec) {
        Item essay = new Item(UUID.randomUUID(), 1, "Describe the chart.", null, spec, null, null, BigDecimal.ONE,
                List.of());
        PackageVersion version = new PackageVersion(UUID.randomUUID(), UUID.randomUUID(), "PRACTICE_SET",
                UUID.randomUUID(), Map.of(),
                List.of(new Section(UUID.randomUUID(), "Writing", "WRITING", null, 1, null, List.of(essay))));
        PracticeAttempt attempt = PracticeAttempt.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                LearningSkill.WRITING, version.packageId(), version.packageVersionId(), Instant.now(), Instant.now(),
                UUID.randomUUID(), null);
        when(essays.latestForPractice(any(), any())).thenReturn(Map.of());
        return assembler.assemble(attempt, version).sections().getFirst().essays().getFirst();
    }

    @Test
    void aShortWritingItemShowsItsFormatWordRangeAndChecklistCriteriaButNoKnowledgePoints() {
        UUID point = UUID.randomUUID();
        PracticeAttemptView.Essay essay = essayWithSpec(Map.of("type", "ESSAY", "task", "SHORT", "format", "REWRITE",
                "minWords", 20, "maxWords", 80, "chartFacts", "private chart figures",
                "checklist", List.of(Map.of("code", "OV", "criterion", "States the trend", "knowledgePointCode", "W_OV",
                        "knowledgePointId", point.toString()))));

        assertThat(essay.task()).isEqualTo("SHORT");
        assertThat(essay.format()).isEqualTo("REWRITE");
        assertThat(essay.minWords()).isEqualTo(20);
        assertThat(essay.maxWords()).isEqualTo(80);
        assertThat(essay.passBand()).isNull();
        assertThat(essay.checklist()).containsExactly(new com.ieltspath.learning.application.curriculum.result
                .LessonResult.ChecklistCriterion("OV", "States the trend"));
        assertThat(essay.toString()).doesNotContain(point.toString()).doesNotContain("private chart figures");
    }

    @Test
    void anOrdinaryEssayHasNoFormatWordCeilingOrChecklist() {
        PracticeAttemptView.Essay essay = openEssay(SAMPLE);

        assertThat(essay.format()).isNull();
        assertThat(essay.maxWords()).isNull();
        assertThat(essay.checklist()).isEmpty();
    }

    @Test
    void anEssayWithoutAnExplanationHasNoSample() {
        assertThat(openEssay(null).sampleAnswer()).isNull();
    }

    private PracticeAttemptView recordedView(com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission answer) {
        Item recorded = new Item(UUID.randomUUID(), 1, "Describe your weekend.", null,
                Map.of("type", "SPEAKING", "durationSeconds", 60, "passBand", 5.5, "private", "never shown"),
                "A tip.", "A hint.", BigDecimal.ONE, List.of());
        Item choice = new Item(UUID.randomUUID(), 2, "Pick one.", List.of(), Map.of("type", "CHOICE", "correct", "A"),
                null, null, BigDecimal.ONE, List.of());
        PackageVersion version = new PackageVersion(UUID.randomUUID(), UUID.randomUUID(), "PRACTICE_SET",
                UUID.randomUUID(), Map.of(),
                List.of(new Section(UUID.randomUUID(), "Speak", "SPEAKING", null, 1, null, List.of(recorded, choice))));
        PracticeAttempt attempt = PracticeAttempt.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                LearningSkill.SPEAKING, version.packageId(), version.packageVersionId(), Instant.now(), Instant.now(),
                UUID.randomUUID(), null);
        when(speaking.findLatestForAttempt(any(), any())).thenReturn(java.util.Optional.ofNullable(answer));
        return assembler.assemble(attempt, version);
    }

    @Test
    void aRecordedItemIsListedApartFromTheQuestionsWithoutItsAnswerSpec() {
        PracticeAttemptView view = recordedView(null);

        assertThat(view.questions()).hasSize(1);
        PracticeAttemptView.Recorded recorded = view.sections().getFirst().recorded().getFirst();
        assertThat(recorded.stem()).isEqualTo("Describe your weekend.");
        assertThat(recorded.durationSeconds()).isEqualTo(60);
        assertThat(recorded.passBand()).isEqualByComparingTo("5.5");
        assertThat(recorded.latestSubmission()).isNull();
        assertThat(view.toString()).doesNotContain("never shown");
    }

    @Test
    void theBandOfARecordedAnswerAppearsOnlyOnceItIsGraded() {
        var waiting = mock(com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission.class);
        when(waiting.id()).thenReturn(UUID.randomUUID());
        when(waiting.status()).thenReturn(com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus.PAYMENT_PENDING);
        when(waiting.overallBand()).thenReturn(new BigDecimal("6.5"));
        assertThat(recordedView(waiting).sections().getFirst().recorded().getFirst().latestSubmission().overallBand()).isNull();

        var graded = mock(com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission.class);
        when(graded.id()).thenReturn(UUID.randomUUID());
        when(graded.status()).thenReturn(com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus.GRADED);
        when(graded.overallBand()).thenReturn(new BigDecimal("5.0"));
        var latest = recordedView(graded).sections().getFirst().recorded().getFirst().latestSubmission();
        assertThat(latest.overallBand()).isEqualByComparingTo("5.0");
        assertThat(latest.passed()).isFalse();
    }
}
