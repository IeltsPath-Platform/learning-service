package com.ieltspath.learning.application.assessment.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore;
import com.ieltspath.learning.application.assessment.result.TestGradesResult;
import com.ieltspath.learning.application.writing.port.EssayGradingJobStore;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GetTestGradesUseCaseTest {
    private final PlacementSpeakingJobStore speaking = mock(PlacementSpeakingJobStore.class);
    private final EssayGradingJobStore writing = mock(EssayGradingJobStore.class);
    private final GetTestGradesUseCase useCase = new GetTestGradesUseCase(speaking, writing, new ObjectMapper());
    private final UUID user = UUID.randomUUID();
    private final UUID attempt = UUID.randomUUID();

    private TestGradesResult.Speaking read(String status, String result, String failureCode) {
        when(speaking.findOwned(attempt, user)).thenReturn(Optional.of(
                new PlacementSpeakingJobStore.Stored(status, result, Instant.now(), failureCode)));
        when(writing.findOwned(attempt, user)).thenReturn(Optional.empty());
        return useCase.execute(user, attempt).speaking();
    }

    @Test
    void aSilentRecordingIsNamedAsTheReasonForNoGrade() {
        assertThat(read("FAILED", null, "NO_SPEECH"))
                .isEqualTo(new TestGradesResult.Speaking("FAILED", null, "NO_SPEECH"));
    }

    @Test
    void theCodeOfATryThatWillBeRepeatedIsNotShown() {
        assertThat(read("PENDING", null, "LLM_FAILED"))
                .isEqualTo(new TestGradesResult.Speaking("PENDING", null, null));
    }

    @Test
    void aGradedRecordingHasItsResultAndNoReason() {
        assertThat(read("GRADED", "{\"overallBand\":6}", null))
                .isEqualTo(new TestGradesResult.Speaking("GRADED", Map.of("overallBand", 6), null));
    }
}
