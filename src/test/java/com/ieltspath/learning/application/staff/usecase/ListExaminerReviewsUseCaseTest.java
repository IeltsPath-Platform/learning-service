package com.ieltspath.learning.application.staff.usecase;

import com.ieltspath.learning.domain.speaking.repository.SpeakingHumanReviewRequestRepository;
import com.ieltspath.learning.domain.writing.repository.HumanReviewRequestRepository.Requested;
import com.ieltspath.learning.domain.writing.repository.HumanReviewRequestRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ListExaminerReviewsUseCaseTest {
    private final HumanReviewRequestRepository requests = mock(HumanReviewRequestRepository.class);
    private final SpeakingHumanReviewRequestRepository speaking = mock(SpeakingHumanReviewRequestRepository.class);
    private final ListExaminerReviewsUseCase useCase = new ListExaminerReviewsUseCase(requests, speaking);
    private final UUID user = UUID.randomUUID();

    private static List<Requested> rows(int count) {
        return IntStream.range(0, count).mapToObj(index -> new Requested(UUID.randomUUID(), UUID.randomUUID(),
                "FREE_WRITING", "TASK_2", "stem " + index, 250, Instant.parse("2026-10-26T10:00:00Z").minusSeconds(index))).toList();
    }

    @Test
    void asksForOneRowMoreThanThePageToKnowWhetherThereIsANextPage() {
        when(requests.findByUser(user, 4, 0)).thenReturn(rows(4));

        var page = useCase.execute(user, 0, 3);

        assertEquals(3, page.items().size());
        assertTrue(page.hasNext());
        assertEquals(3, page.size());
    }

    @Test
    void theLastPageHasNoNext() {
        when(requests.findByUser(user, 7, 0)).thenReturn(rows(5));

        var page = useCase.execute(user, 1, 3);

        assertEquals(2, page.items().size());
        assertFalse(page.hasNext());
        assertEquals(1, page.page());
    }

    @Test
    void keepsThePageWithinBounds() {
        when(requests.findByUser(user, ListExaminerReviewsUseCase.MAX_PAGE_SIZE + 1, 0)).thenReturn(rows(0));

        assertEquals(ListExaminerReviewsUseCase.MAX_PAGE_SIZE, useCase.execute(user, -4, 10_000).size());
        useCase.execute(user, 0, 0);

        verify(requests).findByUser(user, 2, 0);
        verify(speaking).findByUser(user, 2, 0);
    }

    @Test
    void mergesEssaysAndSpeakingAnswersNewestFirst() {
        UUID essayId = UUID.randomUUID();
        UUID answerId = UUID.randomUUID();
        when(requests.findByUser(user, 3, 0)).thenReturn(List.of(new Requested(essayId, UUID.randomUUID(), "FREE_WRITING",
                "TASK_2", "An essay", 250, Instant.parse("2026-12-01T10:00:00Z"))));
        when(speaking.findByUser(user, 3, 0)).thenReturn(List.of(new SpeakingHumanReviewRequestRepository.Requested(answerId,
                UUID.randomUUID(), "PART", "Part 1: Hometown", 4, Instant.parse("2026-12-02T10:00:00Z"))));

        var page = useCase.execute(user, 0, 2);

        assertEquals(List.of(answerId, essayId), page.items().stream().map(ListExaminerReviewsUseCase.Row::submissionId).toList());
        assertEquals(List.of("SPEAKING", "WRITING"), page.items().stream().map(ListExaminerReviewsUseCase.Row::skill).toList());
        assertEquals("SPEAKING_PRACTICE", page.items().getFirst().source());
        assertEquals("PART", page.items().getFirst().task());
        assertEquals(0, page.items().getFirst().wordCount());
        assertFalse(page.hasNext());
    }
}
