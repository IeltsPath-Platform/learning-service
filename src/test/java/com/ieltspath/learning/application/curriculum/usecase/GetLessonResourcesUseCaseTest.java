package com.ieltspath.learning.application.curriculum.usecase;

import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonResources;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.curriculum.exception.LearningGateException;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class GetLessonResourcesUseCaseTest {
    private final LearnerLock lock = mock(LearnerLock.class);
    private final LessonAccess access = mock(LessonAccess.class);
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final GetLessonResourcesUseCase useCase = new GetLessonResourcesUseCase(lock, access, content, transactions);
    private final UUID user = UUID.randomUUID();
    private final UUID lesson = UUID.randomUUID();
    private final LessonAccess.Remote remote = new LessonAccess.Remote(null, List.of(), null, Set.of(), null);

    GetLessonResourcesUseCaseTest() {
        when(access.loadForReading(user, lesson)).thenReturn(remote);
    }

    @Test
    void anOpenLessonReturnsItsResourcesAfterTheGateWithoutTouchingProgress() {
        var resources = new LessonResources(lesson, "## Outcomes", List.of(), List.of());
        when(content.getLessonResources(lesson)).thenReturn(resources);

        assertSame(resources, useCase.execute(user, lesson));

        InOrder order = inOrder(lock, access, content);
        order.verify(lock).lock(user);
        order.verify(access).authorizeToRead(user, remote);
        order.verify(content).getLessonResources(lesson);
        verify(access, never()).refresh(any(), any(), any());
    }

    @Test
    void aLockedLessonNeverFetchesItsResources() {
        var gate = new LearningGateException("LESSON_LOCKED", List.of());
        when(access.authorizeToRead(user, remote)).thenThrow(gate);

        assertSame(gate, assertThrows(LearningGateException.class, () -> useCase.execute(user, lesson)));
        verify(content, never()).getLessonResources(any());
    }
}
