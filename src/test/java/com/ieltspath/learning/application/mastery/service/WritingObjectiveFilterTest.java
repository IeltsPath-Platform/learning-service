package com.ieltspath.learning.application.mastery.service;

import com.ieltspath.learning.domain.mastery.repository.KnowledgePointCatalogRepository;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.mastery.vo.KnowledgePointCatalogEntry;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WritingObjectiveFilterTest {
    private final KnowledgePointCatalogRepository catalog = mock(KnowledgePointCatalogRepository.class);
    private final WritingObjectiveFilter filter = new WritingObjectiveFilter(catalog);
    private final UUID writing = UUID.randomUUID(), reading = UUID.randomUUID(), trap = UUID.randomUUID();
    private final UUID missing = UUID.randomUUID();

    WritingObjectiveFilterTest() {
        when(catalog.findByIds(any())).thenReturn(List.of(
                new KnowledgePointCatalogEntry(writing, UUID.randomUUID(), true, LearningSkill.WRITING),
                new KnowledgePointCatalogEntry(reading, UUID.randomUUID(), true, LearningSkill.READING),
                new KnowledgePointCatalogEntry(trap, UUID.randomUUID(), true, LearningSkill.WRITING, null, writing,
                        "ARTICLE")));
    }

    @Test
    void dropsWritingPointsAndKeepsTrapReadingAndUnknownPointsWithOneCatalogRead() {
        KnowledgeEvidence trapRow = row(trap), readingRow = row(reading), missingRow = row(missing);

        List<KnowledgeEvidence> kept = filter.keep(List.of(row(writing), trapRow, readingRow, missingRow, row(writing)));

        assertThat(kept).containsExactly(trapRow, readingRow, missingRow);
        verify(catalog, times(1)).findByIds(any());
    }

    @Test
    void anEmptyBatchReadsNothing() {
        assertThat(filter.keep(List.of())).isEmpty();

        verify(catalog, never()).findByIds(any());
    }

    @Test
    void aWritingPointIsLeftOutOfTheOrdinaryReviewCandidates() {
        var scope = filter.scope(List.of(writing, reading, trap, missing));

        assertThat(scope.reviewable(List.of(writing, reading, trap, missing))).containsExactly(reading, trap, missing);
        assertThat(scope.excludesOrdinaryReview(writing)).isTrue();
        assertThat(scope.excludesOrdinaryReview(trap)).isFalse();
    }

    private static KnowledgeEvidence row(UUID knowledgePoint) {
        return KnowledgeEvidence.of(knowledgePoint, false, EvidenceSource.LESSON_EXERCISE, UUID.randomUUID());
    }
}
