package com.ieltspath.learning.application.mockexam.usecase;

import com.ieltspath.learning.application.mockexam.exception.MockStartRefusedException;
import com.ieltspath.learning.application.mockexam.port.MockExamClient;
import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.InsufficientPointsException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.domain.gamification.repository.RewardGrantRepository;
import com.ieltspath.learning.domain.mockexam.entity.MockExamStart;
import com.ieltspath.learning.domain.mockexam.repository.MockExamStartRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StartMockExamUseCaseTest {
    private static final int FEE = 12;
    private final UUID userId = UUID.randomUUID();
    private final UUID versionId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();
    private final UUID attemptId = UUID.randomUUID();
    private final UUID ledgerId = UUID.randomUUID();
    private InMemoryStarts starts;
    private AccessClient access;
    private MockExamClient assessment;
    private RewardGrantRepository rewards;
    private StartMockExamUseCase useCase;

    @BeforeEach
    void setUp() {
        starts = new InMemoryStarts();
        access = mock(AccessClient.class);
        assessment = mock(MockExamClient.class);
        rewards = mock(RewardGrantRepository.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        useCase = new StartMockExamUseCase(mock(LearnerLock.class), starts, access, assessment, rewards, transactions, FEE);
        when(assessment.openAttempt(versionId)).thenReturn(Optional.empty());
        when(assessment.start(any(), any())).thenReturn(new MockExamClient.Start(attemptId, MockExamClient.Outcome.CREATED));
        when(access.debit(any(), anyInt(), anyString(), any(), anyString(), anyString())).thenReturn(ledgerId);
    }

    @Test
    void aFreeLearnerPaysTheFeeThenTheExamOpens() {
        var result = useCase.execute(userId, versionId, requestId);

        assertThat(result.attemptId()).isEqualTo(attemptId);
        assertThat(result.pointsCharged()).isEqualTo(FEE);
        assertThat(result.alreadyOpen()).isFalse();
        verify(access).debit(userId, FEE, "MOCK_EXAM", requestId, requestId.toString(), "Mock exam");
        assertThat(starts.get(requestId).status()).isEqualTo(MockExamStart.Status.STARTED);
        assertThat(starts.get(requestId).ledgerEntryId()).isEqualTo(ledgerId);
        assertThat(starts.get(requestId).attemptId()).isEqualTo(attemptId);
    }

    @Test
    void aPremiumLearnerPaysNothing() {
        when(access.premium()).thenReturn(true);

        var result = useCase.execute(userId, versionId, requestId);

        assertThat(result.pointsCharged()).isZero();
        verify(access, never()).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        assertThat(starts.get(requestId).status()).isEqualTo(MockExamStart.Status.STARTED);
    }

    @Test
    void anExamAlreadyOpenIsReturnedWithoutChargingOrKeepingARequest() {
        when(assessment.openAttempt(versionId)).thenReturn(Optional.of(attemptId));

        var result = useCase.execute(userId, versionId, requestId);

        assertThat(result.alreadyOpen()).isTrue();
        assertThat(result.attemptId()).isEqualTo(attemptId);
        verify(access, never()).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        assertThat(starts.find(requestId)).isEmpty();
    }

    @Test
    void aRefusalBeforePayingChargesNothing() {
        when(assessment.openAttempt(versionId)).thenThrow(new MockStartRefusedException(429, "MOCK_LIMIT_REACHED", "hết lượt"));

        assertThatThrownBy(() -> useCase.execute(userId, versionId, requestId)).isInstanceOf(MockStartRefusedException.class);

        verify(access, never()).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        assertThat(starts.find(requestId)).isEmpty();
    }

    @Test
    void tooFewPointsCancelTheStartAndNeverOpenTheExam() {
        when(access.debit(any(), anyInt(), anyString(), any(), anyString(), anyString()))
                .thenThrow(new InsufficientPointsException());

        assertThatThrownBy(() -> useCase.execute(userId, versionId, requestId)).isInstanceOf(InsufficientPointsException.class);

        assertThat(starts.get(requestId).status()).isEqualTo(MockExamStart.Status.CANCELLED);
        verify(assessment, never()).start(any(), any());
        verify(rewards, never()).enqueue(any(UUID.class), any(), anyString(), anyString(), anyInt());
    }

    @Test
    void aRefusalAfterPayingGivesTheFeeBack() {
        when(assessment.start(any(), any())).thenThrow(new MockStartRefusedException(403, "PREMIUM_REQUIRED", "cần Premium"));

        assertThatThrownBy(() -> useCase.execute(userId, versionId, requestId)).isInstanceOf(MockStartRefusedException.class);

        assertThat(starts.get(requestId).status()).isEqualTo(MockExamStart.Status.CANCELLED);
        verify(rewards).enqueue(any(UUID.class), eq(userId), eq("AI_GRADING_REFUND"), eq(ledgerId.toString()), eq(FEE));
    }

    @Test
    void anExamOpenedElsewhereMeanwhileIsReturnedAndTheFeeGivenBack() {
        UUID other = UUID.randomUUID();
        when(assessment.start(any(), any())).thenReturn(new MockExamClient.Start(other, MockExamClient.Outcome.ALREADY_OPEN));

        var result = useCase.execute(userId, versionId, requestId);

        assertThat(result.attemptId()).isEqualTo(other);
        assertThat(result.alreadyOpen()).isTrue();
        assertThat(result.pointsCharged()).isZero();
        verify(rewards).enqueue(any(UUID.class), eq(userId), eq("AI_GRADING_REFUND"), eq(ledgerId.toString()), eq(FEE));
        assertThat(starts.get(requestId).status()).isEqualTo(MockExamStart.Status.CANCELLED);
    }

    @Test
    void whenAssessmentIsDownTheStartStaysPendingAndTheRetryDoesNotPayTwice() {
        when(assessment.start(any(), any())).thenThrow(new LearningRequestException(503, "MOCK_EXAM_UNAVAILABLE", "tạm thời"));

        assertThatThrownBy(() -> useCase.execute(userId, versionId, requestId)).isInstanceOf(LearningRequestException.class);
        assertThat(starts.get(requestId).status()).isEqualTo(MockExamStart.Status.PENDING);
        verify(rewards, never()).enqueue(any(UUID.class), any(), anyString(), anyString(), anyInt());

        org.mockito.Mockito.doReturn(new MockExamClient.Start(attemptId, MockExamClient.Outcome.REPLAYED))
                .when(assessment).start(any(), any());
        var result = useCase.execute(userId, versionId, requestId);

        assertThat(result.attemptId()).isEqualTo(attemptId);
        verify(access, times(1)).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        assertThat(starts.get(requestId).status()).isEqualTo(MockExamStart.Status.STARTED);
    }

    @Test
    void whenAccessIsDownNothingIsOpenedAndTheRetryCompletes() {
        when(access.debit(any(), anyInt(), anyString(), any(), anyString(), anyString()))
                .thenThrow(new AccessUnavailableException(503)).thenReturn(ledgerId);

        assertThatThrownBy(() -> useCase.execute(userId, versionId, requestId)).isInstanceOf(AccessUnavailableException.class);
        verify(assessment, never()).start(any(), any());

        assertThat(useCase.execute(userId, versionId, requestId).attemptId()).isEqualTo(attemptId);
    }

    @Test
    void repeatingASettledRequestReturnsTheSameExamWithoutCallingAnyone() {
        useCase.execute(userId, versionId, requestId);

        var again = useCase.execute(userId, versionId, requestId);

        assertThat(again.attemptId()).isEqualTo(attemptId);
        verify(assessment, times(1)).start(any(), any());
        verify(access, times(1)).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
    }

    @Test
    void aKeyReusedForAnotherExamIsRefused() {
        useCase.execute(userId, versionId, requestId);

        assertThatThrownBy(() -> useCase.execute(userId, UUID.randomUUID(), requestId))
                .isInstanceOfSatisfying(LearningRequestException.class, e -> assertThat(e.getCode()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));
    }

    @Test
    void aCancelledRequestCannotBeReplayed() {
        when(access.debit(any(), anyInt(), anyString(), any(), anyString(), anyString()))
                .thenThrow(new InsufficientPointsException());
        assertThatThrownBy(() -> useCase.execute(userId, versionId, requestId)).isInstanceOf(InsufficientPointsException.class);

        assertThatThrownBy(() -> useCase.execute(userId, versionId, requestId))
                .isInstanceOfSatisfying(LearningRequestException.class, e -> assertThat(e.getCode()).isEqualTo("MOCK_START_CANCELLED"));
    }

    @Test
    void aStartLeftPendingByAnotherRequestIsSettledBeforeANewOneBegins() {
        UUID earlier = UUID.randomUUID();
        starts.createPending(userId, versionId, FEE, earlier);
        when(assessment.start(eq(earlier), any())).thenReturn(new MockExamClient.Start(attemptId, MockExamClient.Outcome.REPLAYED));
        when(assessment.openAttempt(versionId)).thenReturn(Optional.of(attemptId));

        var result = useCase.execute(userId, versionId, requestId);

        assertThat(starts.get(earlier).status()).isEqualTo(MockExamStart.Status.STARTED);
        assertThat(result.alreadyOpen()).isTrue();
        verify(access, times(1)).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
    }

    @Test
    void anUnsettledEarlierStartBlocksANewOneAndTheLearnerIsAskedToRetry() {
        UUID earlier = UUID.randomUUID();
        starts.createPending(userId, versionId, FEE, earlier);
        when(access.debit(any(), anyInt(), anyString(), any(), anyString(), anyString()))
                .thenThrow(new AccessUnavailableException(503));

        assertThatThrownBy(() -> useCase.execute(userId, versionId, requestId)).isInstanceOf(AccessUnavailableException.class);

        assertThat(starts.find(requestId)).isEmpty();
    }

    @Test
    void aRequestWithoutAKeyIsRefused() {
        assertThatThrownBy(() -> useCase.execute(userId, versionId, null))
                .isInstanceOfSatisfying(LearningRequestException.class, e -> assertThat(e.getStatus()).isEqualTo(400));
    }

    private static final class InMemoryStarts implements MockExamStartRepository {
        private final Map<UUID, MockExamStart> rows = new LinkedHashMap<>();

        MockExamStart get(UUID requestId) {
            return rows.get(requestId);
        }

        Optional<MockExamStart> find(UUID requestId) {
            return Optional.ofNullable(rows.get(requestId));
        }

        @Override
        public Optional<MockExamStart> findByRequestId(UUID requestId) {
            return find(requestId);
        }

        @Override
        public Optional<MockExamStart> findByAttemptId(UUID attemptId) {
            return rows.values().stream().filter(row -> attemptId.equals(row.attemptId())).findFirst();
        }

        @Override
        public List<MockExamStart> findPending(UUID userId) {
            return rows.values().stream().filter(row -> row.userId().equals(userId)
                    && row.status() == MockExamStart.Status.PENDING).toList();
        }

        @Override
        public MockExamStart createPending(UUID userId, UUID packageVersionId, int pointCost, UUID requestId) {
            var row = new MockExamStart(UUID.randomUUID(), userId, packageVersionId, pointCost, requestId,
                    MockExamStart.Status.PENDING, null, null);
            rows.put(requestId, row);
            return row;
        }

        @Override
        public void recordPayment(UUID requestId, UUID ledgerEntryId) {
            update(requestId, row -> new MockExamStart(row.id(), row.userId(), row.packageVersionId(), row.pointCost(),
                    requestId, row.status(), ledgerEntryId, row.attemptId()));
        }

        @Override
        public void markStarted(UUID requestId, UUID attemptId) {
            update(requestId, row -> new MockExamStart(row.id(), row.userId(), row.packageVersionId(), row.pointCost(),
                    requestId, MockExamStart.Status.STARTED, row.ledgerEntryId(), attemptId));
        }

        @Override
        public boolean cancel(UUID requestId) {
            var row = rows.get(requestId);
            if (row == null || row.status() != MockExamStart.Status.PENDING) return false;
            update(requestId, current -> new MockExamStart(current.id(), current.userId(), current.packageVersionId(),
                    current.pointCost(), requestId, MockExamStart.Status.CANCELLED, current.ledgerEntryId(),
                    current.attemptId()));
            return true;
        }

        private void update(UUID requestId, java.util.function.UnaryOperator<MockExamStart> change) {
            var row = rows.get(requestId);
            if (row != null && row.status() == MockExamStart.Status.PENDING) rows.put(requestId, change.apply(row));
        }
    }
}