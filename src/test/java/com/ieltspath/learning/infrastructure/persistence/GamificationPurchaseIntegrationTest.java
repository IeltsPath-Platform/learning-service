package com.ieltspath.learning.infrastructure.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.gamification.service.GamificationPurchases;
import com.ieltspath.learning.application.gamification.service.HeartsService;
import com.ieltspath.learning.application.gamification.usecase.HeartsUseCase;
import com.ieltspath.learning.application.gamification.usecase.StreakUseCase;
import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.InsufficientPointsException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
        "spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.open-in-view=false",
        "management.health.rabbit.enabled=false", "learning.messaging.consumer-enabled=false",
        "learning.mastery.backfill-on-startup=false", "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"
})
@Testcontainers(disabledWithoutDocker = true)
class GamificationPurchaseIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("learning_db").withPassword(UUID.randomUUID().toString());
    private static final byte[] KEY = new byte[32];
    static { new SecureRandom().nextBytes(KEY); }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(KEY));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired HeartsService hearts;
    @Autowired HeartsUseCase useCase;
    @Autowired StreakUseCase streak;
    @Autowired LearnerLock lock;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ObjectMapper json;
    @MockitoSpyBean JdbcGamificationPurchaseRepository purchases;
    @MockitoBean AccessClient access;
    @MockitoBean LearningContentClient content;

    private final UUID user = UUID.randomUUID();
    private final UUID request = UUID.randomUUID();
    private final UUID ledger = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        when(access.premium()).thenReturn(false);
        doAnswer(call -> {
            assertPaymentBoundary();
            return ledger;
        }).when(access).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        hearts.lose(user, 2);
    }

    @Test
    void completedKeysCannotBeUsedByAnotherLearnerOrForAnotherBenefit() {
        useCase.refill(user, request);
        UUID otherUser = UUID.randomUUID();
        hearts.lose(otherUser, 2);

        assertConflict(() -> useCase.refill(otherUser, request), "REQUEST_CONFLICT");
        assertConflict(() -> streak.buyFreeze(user, request), "REQUEST_CONFLICT");

        assertEquals(3, hearts.snapshot(otherUser, 5).hearts());
        verify(access, times(1)).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
    }

    @Test
    void aLegacyDebitKeyIsRejectedWithoutGrantingAnotherBenefit() {
        doAnswer(call -> {
            assertPaymentBoundary();
            // Access rejects an old receipt whose reference was the client request ID.
            assertNotEquals(request, call.getArgument(3));
            throw new AccessUnavailableException(409);
        }).when(access).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());

        assertConflict(() -> useCase.refill(user, request), "REQUEST_CONFLICT");
        assertConflict(() -> useCase.refill(user, request), "REQUEST_CONFLICT");

        assertEquals("DECLINED", status());
        assertEquals(3, useCase.view(user).hearts());
        verify(access, times(1)).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
    }

    @Test
    void anUncertainPaymentSurvivesAnOutageAndCanBeRecoveredByReadingHearts() {
        doThrow(new AccessUnavailableException(503)).when(access)
                .debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        assertThrows(AccessUnavailableException.class, () -> useCase.refill(user, request));
        UUID reference = purchaseId();
        assertEquals("PENDING", status());
        assertConflict(() -> useCase.refill(user, UUID.randomUUID()), "PURCHASE_IN_PROGRESS");
        assertEquals(3, useCase.view(user).hearts(), "state remains readable while Access is unavailable");

        doAnswer(call -> {
            assertPaymentBoundary();
            return ledger;
        }).when(access).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        assertEquals(5, useCase.view(user).hearts());
        assertEquals("COMPLETED", status());
        hearts.lose(user, 1);
        assertEquals(5, useCase.refill(user, request).hearts());
        assertEquals(4, useCase.view(user).hearts());
        verify(access, times(3)).debit(eq(user), eq(5), eq("HEART_REFILL"), eq(reference), eq(request.toString()), anyString());
    }

    @Test
    void failureToSaveTheReceiptRollsBackTheBenefitAndRetryUsesTheSameDebit() {
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("Simulated database failure")).doCallRealMethod()
                .when(purchases).complete(eq(request), any(), anyString());

        assertThrows(org.springframework.dao.DataAccessResourceFailureException.class, () -> useCase.refill(user, request));
        assertEquals(3, hearts.snapshot(user, 5).hearts());
        assertEquals("PENDING", status());
        UUID reference = purchaseId();

        assertEquals(5, useCase.refill(user, request).hearts());
        assertEquals("COMPLETED", status());
        assertEquals(ledger, jdbc.queryForObject("SELECT ledger_entry_id FROM gamification_purchases WHERE request_id = ?",
                UUID.class, request));
        verify(access, times(2)).debit(eq(user), eq(5), eq("HEART_REFILL"), eq(reference), eq(request.toString()), anyString());
    }

    @Test
    void aMissingLedgerConfirmationKeepsThePurchasePending() {
        doReturn(null).when(access).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());

        assertThrows(AccessUnavailableException.class, () -> useCase.refill(user, request));

        assertEquals("PENDING", status());
        assertEquals(3, hearts.snapshot(user, 5).hearts());
    }

    @Test
    void anInsufficientBalanceIsRememberedAndANewRequestMayBuyLater() {
        doThrow(new InsufficientPointsException()).doReturn(ledger).when(access)
                .debit(any(), anyInt(), anyString(), any(), anyString(), anyString());

        assertThrows(InsufficientPointsException.class, () -> useCase.refill(user, request));
        assertThrows(InsufficientPointsException.class, () -> useCase.refill(user, request));
        assertEquals("DECLINED", status());
        assertEquals(3, hearts.snapshot(user, 5).hearts());
        assertEquals(5, useCase.refill(user, UUID.randomUUID()).hearts());
        verify(access, times(2)).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
    }

    @Test
    void twoInstancesCompleteOnePurchaseOnceEvenIfTheBenefitIsConsumedBeforeTheSlowerResponse() throws Exception {
        CountDownLatch firstAtAccess = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(call -> {
            assertPaymentBoundary();
            if (calls.incrementAndGet() == 1) {
                firstAtAccess.countDown();
                assertTrue(releaseFirst.await(20, TimeUnit.SECONDS));
            }
            return ledger;
        }).when(access).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        HeartsUseCase otherInstance = new HeartsUseCase(lock, hearts,
                new GamificationPurchases(purchases, lock, access, json, transactions), transactions);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> useCase.refill(user, request));
            try {
                assertTrue(firstAtAccess.await(20, TimeUnit.SECONDS));
                var second = pool.submit(() -> otherInstance.refill(user, request)).get(20, TimeUnit.SECONDS);
                hearts.lose(user, 2);
                releaseFirst.countDown();
                assertEquals(second, first.get(20, TimeUnit.SECONDS));
                assertEquals(3, useCase.view(user).hearts());
            } finally {
                releaseFirst.countDown();
            }
        }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM gamification_purchases WHERE request_id = ?",
                Integer.class, request));
        verify(purchases, times(1)).complete(eq(request), eq(ledger), anyString());
        verify(access, times(2)).debit(eq(user), eq(5), eq("HEART_REFILL"), eq(purchaseId()), eq(request.toString()), anyString());
    }

    private void assertPaymentBoundary() {
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive(), "payment must run after the intent commits");
        assertNotNull(purchaseId(), "the purchase intent must already be durable");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aConfirmedPaymentWinsOverARacingInsufficientBalance(boolean slowerRequestDeclines) throws Exception {
        CountDownLatch firstAtAccess = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(call -> {
            assertPaymentBoundary();
            boolean first = calls.incrementAndGet() == 1;
            if (first) {
                firstAtAccess.countDown();
                assertTrue(releaseFirst.await(20, TimeUnit.SECONDS));
            }
            if (first == slowerRequestDeclines) throw new InsufficientPointsException();
            return ledger;
        }).when(access).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());

        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> useCase.refill(user, request));
            try {
                assertTrue(firstAtAccess.await(20, TimeUnit.SECONDS));
                if (slowerRequestDeclines) {
                    assertEquals(5, useCase.refill(user, request).hearts());
                    hearts.lose(user, 2);
                } else {
                    assertThrows(InsufficientPointsException.class, () -> useCase.refill(user, request));
                }
                releaseFirst.countDown();
                assertEquals(5, first.get(20, TimeUnit.SECONDS).hearts());
                assertEquals(slowerRequestDeclines ? 3 : 5, useCase.view(user).hearts());
                assertEquals("COMPLETED", status());
            } finally {
                releaseFirst.countDown();
            }
        }
        verify(purchases, times(1)).complete(eq(request), eq(ledger), anyString());
    }

    private UUID purchaseId() {
        return jdbc.queryForObject("SELECT id FROM gamification_purchases WHERE request_id = ?", UUID.class, request);
    }

    @Test
    void anUncertainPaymentCannotBeClosedByALaterInsufficientBalance() {
        doThrow(new AccessUnavailableException(503)).doThrow(new InsufficientPointsException()).doReturn(ledger)
                .when(access).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());

        assertThrows(AccessUnavailableException.class, () -> useCase.refill(user, request));
        assertThrows(InsufficientPointsException.class, () -> useCase.refill(user, request));
        assertEquals("PENDING", status());
        assertEquals(3, hearts.snapshot(user, 5).hearts());

        assertEquals(5, useCase.view(user).hearts());
        assertEquals("COMPLETED", status());
    }

    @Test
    void aRacingRejectionAndAFailedLocalSaveStillLeaveThePaidPurchaseRecoverable() throws Exception {
        CountDownLatch firstAtAccess = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(call -> {
            assertPaymentBoundary();
            int number = calls.incrementAndGet();
            if (number == 1) {
                firstAtAccess.countDown();
                assertTrue(releaseFirst.await(20, TimeUnit.SECONDS));
            }
            if (number == 2) throw new InsufficientPointsException();
            return ledger;
        }).when(access).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("Simulated database failure"))
                .doCallRealMethod().when(purchases).complete(eq(request), any(), anyString());

        try (var pool = Executors.newSingleThreadExecutor()) {
            var first = pool.submit(() -> useCase.refill(user, request));
            try {
                assertTrue(firstAtAccess.await(20, TimeUnit.SECONDS));
                assertThrows(InsufficientPointsException.class, () -> useCase.refill(user, request));
                assertEquals("PENDING", status());
                releaseFirst.countDown();
                var failed = assertThrows(java.util.concurrent.ExecutionException.class,
                        () -> first.get(20, TimeUnit.SECONDS));
                assertInstanceOf(org.springframework.dao.DataAccessResourceFailureException.class, failed.getCause());
            } finally {
                releaseFirst.countDown();
            }
        }
        assertEquals("PENDING", status());
        assertEquals(3, hearts.snapshot(user, 5).hearts());
        assertEquals(5, useCase.view(user).hearts());
        assertEquals("COMPLETED", status());
        assertEquals(0, jdbc.queryForObject("SELECT unresolved_payments FROM gamification_purchases WHERE request_id = ?",
                Integer.class, request));
    }

    private String status() {
        return jdbc.queryForObject("SELECT status FROM gamification_purchases WHERE request_id = ?", String.class, request);
    }

    private static void assertConflict(org.junit.jupiter.api.function.Executable action, String code) {
        LearningRequestException error = assertThrows(LearningRequestException.class, action);
        assertEquals(409, error.getStatus());
        assertEquals(code, error.getCode());
    }
}
