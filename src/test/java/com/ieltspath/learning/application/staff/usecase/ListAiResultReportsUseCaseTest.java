package com.ieltspath.learning.application.staff.usecase;

import com.ieltspath.learning.application.staff.result.AiResultReportPage;
import com.ieltspath.learning.domain.staff.aggregate.AiResultReport;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository.Listing;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ListAiResultReportsUseCaseTest {
    private final AiResultReportRepository reports = mock(AiResultReportRepository.class);
    private final ListAiResultReportsUseCase useCase = new ListAiResultReportsUseCase(reports);
    private final UUID learner = UUID.randomUUID();

    private Listing listing(String preview) {
        return new Listing(AiResultReport.open(UUID.randomUUID(), learner, AiResultSubjectType.WRITING_SUBMISSION,
                UUID.randomUUID(), AiResultReportReason.OFFENSIVE, null, 0, null, Instant.parse("2026-12-02T08:00:00Z"), java.time.Duration.ofHours(72)),
                preview);
    }

    private List<Listing> listings(int count) {
        List<Listing> rows = new ArrayList<>();
        for (int index = 0; index < count; index++) rows.add(listing("Question " + index));
        return rows;
    }

    @Test
    void aPageAsksForOneReportMoreThanItShowsToKnowWhetherAnotherFollows() {
        when(reports.findByUser(learner, 21, 40)).thenReturn(listings(21));

        AiResultReportPage page = useCase.execute(learner, 2, 20);

        verify(reports).findByUser(learner, 21, 40);
        assertThat(page.items()).hasSize(20);
        assertThat(page.hasNext()).isTrue();
        assertThat(page.page()).isEqualTo(2);
        assertThat(page.size()).isEqualTo(20);
        assertThat(page.items().get(0).promptPreview()).isEqualTo("Question 0");
    }

    @Test
    void theAssessmentAttemptOfATestEssayTravelsWithItsItem() {
        UUID attempt = UUID.randomUUID();
        when(reports.findByUser(learner, 21, 0)).thenReturn(List.of(new Listing(listing("Essay").report(), "Essay", attempt),
                listing("Writing")));

        AiResultReportPage page = useCase.execute(learner, 0, 20);

        assertThat(page.items().get(0).attemptId()).isEqualTo(attempt);
        assertThat(page.items().get(1).attemptId()).isNull();
    }

    @Test
    void theLastPageHasNoNext() {
        when(reports.findByUser(learner, 21, 0)).thenReturn(listings(7));

        AiResultReportPage page = useCase.execute(learner, 0, 20);

        assertThat(page.items()).hasSize(7);
        assertThat(page.hasNext()).isFalse();
    }

    @Test
    void anExactlyFullPageWithNothingAfterItHasNoNext() {
        when(reports.findByUser(learner, 21, 0)).thenReturn(listings(20));

        assertThat(useCase.execute(learner, 0, 20).hasNext()).isFalse();
    }

    @Test
    void pageAndSizeAreBroughtIntoRange() {
        when(reports.findByUser(learner, 51, 0)).thenReturn(listings(0));
        when(reports.findByUser(learner, 2, 0)).thenReturn(listings(0));

        assertThat(useCase.execute(learner, -3, 500).size()).isEqualTo(50);
        assertThat(useCase.execute(learner, 0, 0).size()).isEqualTo(1);
        verify(reports).findByUser(learner, 51, 0);
        verify(reports).findByUser(learner, 2, 0);
    }

    @Test
    void aLongQuestionIsCutToAtMost160CharactersWithAnEllipsis() {
        String preview = ListAiResultReportsUseCase.preview("  " + "word ".repeat(80));

        assertThat(preview).hasSize(160).endsWith("…");
        assertThat(ListAiResultReportsUseCase.preview("Short question")).isEqualTo("Short question");
        assertThat(ListAiResultReportsUseCase.preview("x".repeat(160))).hasSize(160).doesNotEndWith("…");
        assertThat(ListAiResultReportsUseCase.preview("  ")).isNull();
        assertThat(ListAiResultReportsUseCase.preview(null)).isNull();
    }
}
