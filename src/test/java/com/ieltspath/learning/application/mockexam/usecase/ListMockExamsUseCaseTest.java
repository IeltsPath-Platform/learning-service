package com.ieltspath.learning.application.mockexam.usecase;

import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.MockPackage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ListMockExamsUseCaseTest {
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final AccessClient access = mock(AccessClient.class);
    private final MockPackage exam = new MockPackage(UUID.randomUUID(), UUID.randomUUID(), "MOCK-1", "Mock 1", true);

    @Test
    void aFreeLearnerSeesTheFeeAndTheExams() {
        when(access.premium()).thenReturn(false);
        when(content.getMockPackages()).thenReturn(List.of(exam));

        var catalog = new ListMockExamsUseCase(content, access, 12).execute();

        assertFalse(catalog.premium());
        assertEquals(12, catalog.pointCost());
        assertEquals(List.of(exam), catalog.exams());
    }

    @Test
    void aPremiumLearnerPaysNothing() {
        when(access.premium()).thenReturn(true);
        when(content.getMockPackages()).thenReturn(List.of(exam));

        var catalog = new ListMockExamsUseCase(content, access, 12).execute();

        assertTrue(catalog.premium());
        assertEquals(0, catalog.pointCost());
    }
}
