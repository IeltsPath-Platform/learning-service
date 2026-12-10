package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingRecording;
import com.ieltspath.learning.domain.speaking.vo.SpeakingScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.config.import=", "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false", "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.open-in-view=false",
        "management.health.rabbit.enabled=false", "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class ExaminerFallbackIntegrationTest {
    @Container static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("learning_db").withPassword(UUID.randomUUID().toString());
    private static final byte[] KEY = new byte[32];
    static { new java.security.SecureRandom().nextBytes(KEY); }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(KEY));
    }
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired WritingSubmissionRepository essays;
    @Autowired SpeakingSubmissionRepository speaking;
    @Autowired com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository attempts;
    @Autowired com.ieltspath.learning.application.writing.usecase.ApplyHumanReviewResultUseCase writingResults;
    @Autowired com.ieltspath.learning.application.practice.usecase.ApplySpeakingExaminerResultUseCase speakingResults;
    @Autowired com.ieltspath.learning.application.writing.usecase.GetWritingSubmissionUseCase readEssay;
    @Autowired com.ieltspath.learning.application.writing.usecase.HumanReviewUseCase humanReview;
    @Autowired com.ieltspath.learning.application.speaking.usecase.GetSpeakingSubmissionUseCase readSpeech;
    @Autowired com.ieltspath.learning.application.writing.usecase.CloseExaminerFallbackUseCase closure;
    @Autowired com.ieltspath.learning.infrastructure.messaging.GradingExpiryListener expiryListener;
    @Autowired com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository sends;
    @MockitoBean HumanReviewClient client;
    @MockitoBean LearningContentClient content;
    @MockitoBean AccessClient access;
    @MockitoBean com.ieltspath.commonstorage.ObjectStorage storage;
    @Autowired com.ieltspath.learning.infrastructure.scheduler.SpeakingRecordingRetentionJob retentionJob;
    UUID user;
    @BeforeEach void prepare() {
        user = UUID.randomUUID();
        when(client.createReview(any())).thenAnswer(call -> ((HumanReviewClient.CreateReview) call.getArgument(0)).requestId());
        when(client.createSpeakingReview(any())).thenAnswer(call -> ((HumanReviewClient.CreateSpeakingReview) call.getArgument(0)).requestId());
        when(access.debit(any(), anyInt(), anyString(), any(), anyString(), anyString())).thenAnswer(call -> UUID.nameUUIDFromBytes(call.getArgument(4).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        when(content.getActiveRubric(any())).thenReturn(new LearningContentClient.Rubric("IELTS_TASK_2", "TASK_2", 1, null, List.of(), List.of()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"LLM_UNAVAILABLE", "AI_BUSY", "INVALID_GRADE", "INVALID_PROMPT", "RUBRIC_UNAVAILABLE",
            "PROMPT_VERSION_UNAVAILABLE", "GRADING_ABANDONED"})
    void technicalWritingFailuresAreSentForThePriceOfAnAiGradingAndNoCredit(String code) throws Exception {
        UUID id = essay(code);
        sendWriting(id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("AWAITING_EXAMINER"))
                .andExpect(jsonPath("$.remainingToday").value(1));
        assertEquals(0, essays.findOwned(id, user).orElseThrow().pointCost());
        verify(access).debit(eq(user), eq(5), eq("EXAMINER_FALLBACK"), eq(id), eq("examiner-fallback:" + id), anyString());
        verify(client, never()).consumeCredit(any());
    }

    @Test void aPremiumSubmissionHasNothingToPay() throws Exception {
        UUID id = essay("INVALID_GRADE", 0);
        sendWriting(id).andExpect(status().isOk());
        verify(access, never()).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        verify(client).createReview(any());
    }

    @Test void repeatedSendingUsesOnePlaceOneReviewAndOneDebit() throws Exception {
        UUID id = essay("INVALID_GRADE");
        sendWriting(id).andExpect(status().isOk());
        sendWriting(id).andExpect(status().isOk()).andExpect(jsonPath("$.remainingToday").value(1));
        verify(client, times(1)).createReview(any());
        verify(access, times(1)).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM examiner_fallback_sends WHERE user_id=? AND NOT released", Integer.class, user));
    }

    @Test void notEnoughPointsStopsTheSendAndFreesThePlace() throws Exception {
        UUID id = essay("INVALID_GRADE");
        doThrow(new com.ieltspath.learning.application.shared.exception.InsufficientPointsException()).when(access)
                .debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        sendWriting(id).andExpect(status().isPaymentRequired()).andExpect(jsonPath("$.code").value("INSUFFICIENT_POINTS"));
        assertEquals("FAILED", essays.findOwned(id, user).orElseThrow().status().name());
        assertEquals(5, essays.findOwned(id, user).orElseThrow().pointCost());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM examiner_fallback_sends WHERE user_id=? AND NOT released", Integer.class, user));
        verify(client, never()).createReview(any());
    }

    @Test void anUnreachablePaymentServiceKeepsThePlaceAndTheNextCallFinishesTheSend() throws Exception {
        UUID id = essay("INVALID_GRADE");
        doThrow(new com.ieltspath.learning.application.shared.exception.AccessUnavailableException(503)).when(access)
                .debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        sendWriting(id).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("PAYMENT_UNAVAILABLE"));
        assertEquals("AWAITING_EXAMINER", essays.findOwned(id, user).orElseThrow().status().name());
        verify(client, never()).createReview(any());
        doReturn(UUID.randomUUID()).when(access).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        sendWriting(id).andExpect(status().isOk());
        verify(client, times(1)).createReview(any());
    }

    @Test void freeLimitIsSharedBetweenWritingAndSpeaking() throws Exception {
        sendWriting(essay("INVALID_GRADE")).andExpect(status().isOk());
        sendSpeaking(speech("INVALID_GRADE"), true).andExpect(status().isOk()).andExpect(jsonPath("$.remainingToday").value(0));
        sendWriting(essay("AI_BUSY")).andExpect(status().isTooManyRequests());
        verify(client, never()).consumeCredit(any());
    }

    @Test void concurrentRequestsCannotExceedTheSharedDailyLimit() throws Exception {
        List<UUID> ids = List.of(essay("INVALID_GRADE"), essay("INVALID_GRADE"), essay("INVALID_GRADE"));
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(3)) {
            var futures = ids.stream().map(id -> workers.submit(() -> {
                start.await();
                return sendWriting(id).andReturn().getResponse().getStatus();
            })).toList();
            start.countDown();
            var results = new java.util.ArrayList<Integer>();
            for (var future : futures) results.add(future.get(30, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(2, results.stream().filter(status -> status == 200).count());
            assertEquals(1, results.stream().filter(status -> status == 429).count());
        }
    }

    @Test void premiumHasFourPlacesAndTheNextDayStartsFresh() throws Exception {
        when(access.premium()).thenReturn(true);
        for (int i = 0; i < 4; i++) sendWriting(essay("INVALID_GRADE")).andExpect(status().isOk());
        UUID next = essay("INVALID_GRADE");
        sendWriting(next).andExpect(status().isTooManyRequests());
        jdbc.update("UPDATE examiner_fallback_sends SET sent_day=sent_day-1 WHERE user_id=?", user);
        sendWriting(next).andExpect(status().isOk()).andExpect(jsonPath("$.remainingToday").value(3));
    }

    @Test void refusalRestoresTheSubmissionReleasesThePlaceAndGivesTheFeeBack() throws Exception {
        UUID id = essay("INVALID_GRADE");
        UUID ledger = UUID.randomUUID();
        doReturn(ledger).when(access).debit(any(), anyInt(), anyString(), any(), anyString(), anyString());
        doThrow(new LearningRequestException(502, "HUMAN_REVIEW_REJECTED", "Yêu cầu bị từ chối.")).when(client).createReview(any());
        sendWriting(id).andExpect(status().isServiceUnavailable());
        assertEquals("FAILED", essays.findOwned(id, user).orElseThrow().status().name());
        assertEquals(5, essays.findOwned(id, user).orElseThrow().pointCost());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM examiner_fallback_sends WHERE user_id=? AND NOT released", Integer.class, user));
        assertEquals(5, jdbc.queryForObject(
                "SELECT amount FROM reward_grants WHERE user_id=? AND reason='AI_GRADING_REFUND' AND reference_id=?",
                Integer.class, user, ledger.toString()));
        doReturn(UUID.randomUUID()).when(client).createReview(any());
        sendWriting(id).andExpect(status().isOk()).andExpect(jsonPath("$.remainingToday").value(1));
    }

    @Test void uncertainDeliveryKeepsThePlaceAndCanBeCompleted() throws Exception {
        UUID id = essay("INVALID_GRADE");
        doThrow(new LearningRequestException(503, "HUMAN_GRADING_UNAVAILABLE", "Dịch vụ chưa sẵn sàng.")).when(client).createReview(any());
        sendWriting(id).andExpect(status().isServiceUnavailable());
        assertEquals("AWAITING_EXAMINER", essays.findOwned(id, user).orElseThrow().status().name());
        clearInvocations(access);
        assertTrue(readEssay.execute(user, id).examinerFallbackAvailable());
        verifyNoInteractions(access);
        doReturn(UUID.randomUUID()).when(client).createReview(any());
        sendWriting(id).andExpect(status().isOk()).andExpect(jsonPath("$.remainingToday").value(1));
    }

    @Test void ownershipAndQuotaFailuresCannotBeSent() throws Exception {
        sendWriting(essay("DAILY_LIMIT_REACHED")).andExpect(status().isConflict());
        UUID id = essay("INVALID_GRADE");
        user = UUID.randomUUID();
        sendWriting(id).andExpect(status().isNotFound());
        verify(client, never()).createReview(any());
    }

    @Test void aGradedSubmissionCannotUseTheFreeSend() throws Exception {
        UUID id = essay("INVALID_GRADE");
        var saved = essays.findOwned(id, user).orElseThrow();
        saved.restart(Instant.now());
        essays.save(saved);
        saved.recordGrade(new com.ieltspath.learning.domain.writing.vo.WritingGrade(List.of(), List.of(), "Đã chấm.", java.math.BigDecimal.valueOf(6)));
        essays.save(saved);
        saved.markGraded(UUID.randomUUID());
        essays.save(saved);
        sendWriting(id).andExpect(status().isConflict());
        verify(client, never()).createReview(any());
    }

    @Test void reviewSetEssaysRemainExcluded() throws Exception {
        UUID id = essay("INVALID_GRADE");
        UUID attempt = UUID.randomUUID();
        attempts.insert(com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt.startFree(attempt, user,
                UUID.randomUUID(), java.util.Set.of(com.ieltspath.learning.domain.shared.vo.LearningSkill.WRITING),
                UUID.randomUUID(), UUID.randomUUID(), Instant.now()));
        jdbc.update("UPDATE lesson_writing_submissions SET source='PRACTICE_ITEM',lesson_id=?,practice_attempt_id=? WHERE id=?", UUID.randomUUID(), attempt, id);
        assertFalse(readEssay.execute(user, id).examinerFallbackAvailable());
        sendWriting(id).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REVIEW_ESSAY_AI_ONLY"));
        verify(client, never()).createReview(any());
    }

    @Test void unavailablePremiumStatusUsesTheFreeLimit() throws Exception {
        when(access.premium()).thenThrow(new com.ieltspath.learning.application.shared.exception.AccessUnavailableException(503));
        sendWriting(essay("INVALID_GRADE")).andExpect(status().isOk());
        sendWriting(essay("INVALID_GRADE")).andExpect(status().isOk());
        sendWriting(essay("INVALID_GRADE")).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.details.code").value("EXAMINER_FALLBACK_LIMIT"));
    }

    @Test void speakingRequiresConsentAndStoredRecordings() throws Exception {
        UUID id = speech("INVALID_GRADE");
        sendSpeaking(id, false).andExpect(status().isUnprocessableEntity());
        jdbc.update("UPDATE speaking_recordings SET object_key=null,uploaded_at=null WHERE submission_id=?", id);
        sendSpeaking(id, true).andExpect(status().isConflict());
        verify(client, never()).createSpeakingReview(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"TRANSCRIPT_TOO_LONG", "RUBRIC_UNUSABLE", "INVALID_GRADE", "SPEECH_RESULT_INVALID", "MAX_ATTEMPTS_REACHED"})
    void technicalSpeakingFailuresCanBeSentWithConsent(String code) throws Exception {
        UUID id = speech(code);
        sendSpeaking(id, true).andExpect(status().isOk());
        verify(access).debit(eq(user), eq(5), eq("EXAMINER_FALLBACK"), eq(id), eq("examiner-fallback:" + id), anyString());
        assertEquals(0, speaking.findOwned(id, user).orElseThrow().pointCost());
        assertEquals("EXAMINER", speaking.findOwned(id, user).orElseThrow().gradingMode().name());
    }

    @Test void earlySpeakingResultConnectsToTheReservedRequest() throws Exception {
        UUID id = speech("INVALID_GRADE");
        UUID review = com.ieltspath.learning.application.writing.usecase.HumanReviewUseCase.requestId(id);
        doAnswer(call -> {
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            assertTrue(speakingResults.execute(result(id, review)));
            return review;
        }).when(client).createSpeakingReview(any());
        sendSpeaking(id, true).andExpect(status().isOk());
        assertEquals(review, jdbc.queryForObject("SELECT review_submission_id FROM speaking_human_review_requests WHERE submission_id=?", UUID.class, id));
    }

    @Test void earlyWritingResultIsAppliedOnceBeforeTheReplyIsStored() throws Exception {
        UUID id = essay("INVALID_GRADE");
        UUID review = com.ieltspath.learning.application.writing.usecase.HumanReviewUseCase.requestId(id);
        doAnswer(call -> {
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            var request = (HumanReviewClient.CreateReview) call.getArgument(0);
            assertEquals("LLM_FAILED", request.systemReason());
            writingResults.execute(result(id, review));
            writingResults.execute(result(id, review));
            return review;
        }).when(client).createReview(any());
        sendWriting(id).andExpect(status().isOk());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM human_review_outcomes WHERE submission_id=?", Integer.class, id));
    }

    private com.ieltspath.learning.application.writing.command.HumanReviewResult result(UUID id, UUID review) {
        return new com.ieltspath.learning.application.writing.command.HumanReviewResult(UUID.randomUUID(), user, review, id,
                List.of(new com.ieltspath.learning.application.writing.command.HumanReviewResult.Criterion("taskResponse", java.math.BigDecimal.valueOf(6))), List.of());
    }

    @Test void aRubricOutageStillSendsAPlaceholderWithoutChoosingAnExaminer() throws Exception {
        when(content.getActiveRubric(any())).thenThrow(new LearningRequestException(503, "RUBRIC_UNAVAILABLE", "Chưa tải được thang chấm."));
        doAnswer(call -> {
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            var request = (HumanReviewClient.CreateReview) call.getArgument(0);
            assertEquals("IELTS_TASK_2", request.rubricCode());
            assertEquals(1, request.rubricVersion());
            assertNull(request.examinerId());
            assertEquals("LLM_FAILED", request.systemReason());
            return UUID.randomUUID();
        }).when(client).createReview(any());
        sendWriting(essay("RUBRIC_UNAVAILABLE")).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"NO_SPEECH", "INSTANCE_STOPPED", "SPEECH_UNAVAILABLE"})
    void recoverableOrEmptyRecordingsCannotBeSent(String code) throws Exception {
        UUID id = speech(code);
        assertFalse(readSpeech.execute(user, id).examinerFallbackAvailable());
        sendSpeaking(id, true).andExpect(status().isConflict());
    }

    @Test void recordingsStayAvailableWhileTheSystemRequestWaitsForAnExaminer() throws Exception {
        UUID id = speech("INVALID_GRADE");
        sendSpeaking(id, true).andExpect(status().isOk());
        jdbc.update("UPDATE speaking_submissions SET created_at=CURRENT_TIMESTAMP-INTERVAL '200 days' WHERE id=?", id);
        assertTrue(speaking.findExpiredBefore(Instant.now(), 100).stream().noneMatch(value -> value.id().equals(id)));
        assertFalse(speaking.deleteExpired(id, Instant.now()));
    }

    @Test void expiryRefundsOnceAndResendingUsesNewDebitAndReviewIdentities() throws Exception {
        UUID id = essay("INVALID_GRADE");
        sendWriting(id).andExpect(status().isOk());
        var first = sends.find(id).orElseThrow();
        assertNotNull(first.ledgerEntryId());
        expire(id, first.reviewSubmissionId(), "WRITING");
        expire(id, first.reviewSubmissionId(), "WRITING");
        assertEquals("FAILED", essays.findOwned(id, user).orElseThrow().status().name());
        assertEquals("INVALID_GRADE", essays.findOwned(id, user).orElseThrow().failureCode());
        assertEquals(5, essays.findOwned(id, user).orElseThrow().pointCost());
        assertTrue(readEssay.execute(user, id).examinerFallbackAvailable());
        assertEquals(1, refunds());
        assertEquals(1, sends.count(user, first.day()));
        sendWriting(id).andExpect(status().isOk()).andExpect(jsonPath("$.remainingToday").value(0));
        var second = sends.find(id).orElseThrow();
        assertEquals(2, second.generation());
        assertNotEquals(first.reviewSubmissionId(), second.reviewSubmissionId());
        assertNotEquals(first.ledgerEntryId(), second.ledgerEntryId());
        verify(access).debit(eq(user), eq(5), eq("EXAMINER_FALLBACK"), eq(id), eq("examiner-fallback:" + id + ":2"), anyString());
        expire(id, first.reviewSubmissionId(), "WRITING");
        assertEquals("AWAITING_EXAMINER", essays.findOwned(id, user).orElseThrow().status().name());
        assertTrue(sends.find(id).orElseThrow().open());
        assertEquals(1, refunds());
        writingResults.execute(result(id, first.reviewSubmissionId()));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM human_review_outcomes WHERE submission_id=?", Integer.class, id));
        writingResults.execute(result(id, second.reviewSubmissionId()));
        expire(id, second.reviewSubmissionId(), "WRITING");
        assertEquals(1, refunds());
        assertNotNull(sends.find(id).orElseThrow().completedAt());
        verify(client, never()).refundCredit(any());
    }

    @ParameterizedTest @ValueSource(strings = {"WRITING", "SPEAKING"})
    void learnerCancellationRefundsOnlyItsGenerationAndKeepsDailyQuota(String skill) throws Exception {
        UUID id = "WRITING".equals(skill) ? essay("INVALID_GRADE") : speech("INVALID_GRADE");
        if ("WRITING".equals(skill)) sendWriting(id).andExpect(status().isOk()); else sendSpeaking(id, true).andExpect(status().isOk());
        var first = sends.find(id).orElseThrow();
        when(client.cancelReview(first.reviewSubmissionId())).thenAnswer(call -> {
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            return new HumanReviewClient.Review(first.reviewSubmissionId(), "CANCELLED", null, null, null, null, null, null);
        });
        cancel(first.reviewSubmissionId()).andExpect(status().isOk());
        cancel(first.reviewSubmissionId()).andExpect(status().isOk());
        assertEquals(1, refunds());
        assertEquals(1, sends.count(user, first.day()));
        assertFalse(sends.find(id).orElseThrow().open());
        if ("WRITING".equals(skill)) {
            assertEquals("FAILED", essays.findOwned(id, user).orElseThrow().status().name());
            sendWriting(id).andExpect(status().isOk());
        } else {
            assertEquals("NEEDS_EXAMINER", speaking.findOwned(id, user).orElseThrow().status().name());
            sendSpeaking(id, true).andExpect(status().isOk());
        }
        var second = sends.find(id).orElseThrow();
        assertEquals(2, second.generation());
        cancel(first.reviewSubmissionId()).andExpect(status().isOk());
        expire(id, first.reviewSubmissionId(), skill);
        assertTrue(sends.find(id).orElseThrow().open());
        assertEquals(1, refunds());
        expire(id, second.reviewSubmissionId(), skill);
        assertEquals(2, refunds());
        assertEquals(2, sends.count(user, second.day()));
        verify(client, never()).refundCredit(any());
    }

    @Test void speakingCompletionBeforeExpiryKeepsTheFee() throws Exception {
        UUID id = speech("INVALID_GRADE");
        sendSpeaking(id, true).andExpect(status().isOk());
        var send = sends.find(id).orElseThrow();
        speakingResults.execute(result(id, send.reviewSubmissionId()));
        expire(id, send.reviewSubmissionId(), "SPEAKING");
        assertEquals(0, refunds());
        assertEquals("AWAITING_EXAMINER", speaking.findOwned(id, user).orElseThrow().status().name());
    }

    @Test void closedFallbackGradedByAiCanPurgeItsExpiredRecording() throws Exception {
        UUID id = speech("INVALID_GRADE");
        sendSpeaking(id, true).andExpect(status().isOk());
        expire(id, sends.find(id).orElseThrow().reviewSubmissionId(), "SPEAKING");
        var submission = speaking.findOwned(id, user).orElseThrow();
        submission.paymentPending(java.util.Map.of("overallBand", 6), new java.math.BigDecimal("6"), Instant.now());
        submission.graded(UUID.randomUUID(), Instant.now());
        speaking.save(submission);
        jdbc.update("UPDATE speaking_submissions SET created_at=CURRENT_TIMESTAMP-INTERVAL '100 days' WHERE id=?", id);
        jdbc.update("UPDATE examiner_fallback_sends SET closed_at=CURRENT_TIMESTAMP-INTERVAL '5 days' WHERE submission_id=?", id);

        assertDoesNotThrow(retentionJob::purgeBatch);

        verify(storage).delete(anyString(), eq("speaking/recording.webm"));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM speaking_recordings WHERE submission_id=? AND object_key IS NOT NULL", Integer.class, id));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM speaking_recording_purges WHERE submission_id=?", Integer.class, id));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void chosenTeacherAfterClosedFallbackUsesANewStableRequest(boolean resultBeforeResponse) throws Exception {
        UUID id = essay("INVALID_GRADE");
        sendWriting(id).andExpect(status().isOk());
        UUID closedReview = sends.find(id).orElseThrow().reviewSubmissionId();
        expire(id, closedReview, "WRITING");
        jdbc.update("UPDATE lesson_writing_submissions SET status='GRADED',result='{}'::jsonb,overall_band=6,passed=true,debit_ledger_entry_id=? WHERE id=?", UUID.randomUUID(), id);
        UUID examiner = UUID.randomUUID();
        when(client.consumeCredit(id)).thenReturn(new HumanReviewClient.CreditCharge(1, true));
        doAnswer(call -> {
            var request = (HumanReviewClient.CreateReview) call.getArgument(0);
            assertNotEquals(closedReview, request.requestId());
            assertEquals(examiner, request.examinerId());
            if (resultBeforeResponse) {
                assertThrows(IllegalStateException.class, () -> writingResults.execute(result(id, request.requestId())));
                assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM human_review_outcomes WHERE submission_id=?", Integer.class, id));
            }
            return request.requestId();
        }).when(client).createReview(any());

        UUID chosen = humanReview.request(user, id, examiner);

        assertNotEquals(closedReview, chosen);
        assertEquals(chosen, humanReview.request(user, id, examiner));
        verify(client, times(1)).consumeCredit(id);
        assertEquals(1, refunds());
        writingResults.execute(result(id, closedReview));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM human_review_outcomes WHERE submission_id=?", Integer.class, id));
        writingResults.execute(result(id, chosen));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM human_review_outcomes WHERE submission_id=? AND review_submission_id=?", Integer.class, id, chosen));
    }

    @Test void oldSpeakingRecordingHasFourDaysAfterClosureAndCannotBeResentAfterCleanup() throws Exception {
        UUID id = speech("INVALID_GRADE");
        jdbc.update("UPDATE speaking_submissions SET created_at=CURRENT_TIMESTAMP-INTERVAL '88 days' WHERE id=?", id);
        sendSpeaking(id, true).andExpect(status().isOk());
        jdbc.update("UPDATE speaking_submissions SET created_at=CURRENT_TIMESTAMP-INTERVAL '92 days' WHERE id=?", id);
        var send = sends.find(id).orElseThrow();
        expire(id, send.reviewSubmissionId(), "SPEAKING");
        Instant cutoff = Instant.now().minusSeconds(90L * 86400);
        assertFalse(speaking.preparePurge(id, cutoff));
        jdbc.update("UPDATE examiner_fallback_sends SET closed_at=CURRENT_TIMESTAMP-INTERVAL '95 hours' WHERE submission_id=?", id);
        assertFalse(speaking.preparePurge(id, cutoff));
        jdbc.update("UPDATE examiner_fallback_sends SET closed_at=CURRENT_TIMESTAMP-INTERVAL '97 hours' WHERE submission_id=?", id);
        assertTrue(speaking.preparePurge(id, cutoff));
        assertTrue(speaking.findOwned(id, user).isEmpty());
        assertEquals(404, assertThrows(LearningRequestException.class, () -> readSpeech.execute(user, id)).getStatus());
        sendSpeaking(id, true).andExpect(status().isNotFound());
        var purges = speaking.claimRecordingPurges(Instant.now(), 100);
        assertTrue(purges.stream().anyMatch(value -> value.submissionId().equals(id)));
        assertTrue(speaking.claimRecordingPurges(Instant.now(), 100).isEmpty());
        speaking.finishRecordingPurge(id);
        assertFalse(speaking.preparePurge(id, cutoff));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void finishedFallbackSubmissionIsDeletedAfterRetention(boolean completed) throws Exception {
        UUID id = speech("INVALID_GRADE");
        sendSpeaking(id, true).andExpect(status().isOk());
        var send = sends.find(id).orElseThrow();
        if (completed) speakingResults.execute(result(id, send.reviewSubmissionId()));
        else {
            expire(id, send.reviewSubmissionId(), "SPEAKING");
            jdbc.update("UPDATE examiner_fallback_sends SET closed_at=CURRENT_TIMESTAMP-INTERVAL '97 hours' WHERE submission_id=?", id);
        }
        jdbc.update("UPDATE speaking_submissions SET created_at=CURRENT_TIMESTAMP-INTERVAL '100 days' WHERE id=?", id);

        assertTrue(speaking.preparePurge(id, Instant.now().minusSeconds(90L * 86400)));

        assertTrue(speaking.findOwned(id, user).isEmpty());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM speaking_recordings WHERE submission_id=?", Integer.class, id));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM speaking_recording_purges WHERE submission_id=?", Integer.class, id));
        speaking.finishRecordingPurge(id);
    }

    @Test void youngSpeakingRecordingKeepsItsNormalNinetyDayRetentionAfterClosure() throws Exception {
        UUID id = speech("INVALID_GRADE");
        sendSpeaking(id, true).andExpect(status().isOk());
        expire(id, sends.find(id).orElseThrow().reviewSubmissionId(), "SPEAKING");
        jdbc.update("UPDATE speaking_submissions SET created_at=CURRENT_TIMESTAMP-INTERVAL '10 days' WHERE id=?", id);
        jdbc.update("UPDATE examiner_fallback_sends SET closed_at=CURRENT_TIMESTAMP-INTERVAL '5 days' WHERE submission_id=?", id);
        assertFalse(speaking.preparePurge(id, Instant.now().minusSeconds(90L * 86400)));
        assertTrue(speaking.findOwned(id, user).orElseThrow().hasAllRecordings());
    }

    @Test void eachSpeakingClosureRestartsTheConfiguredRecordingGrace() throws Exception {
        UUID id = speech("INVALID_GRADE");
        jdbc.update("UPDATE speaking_submissions SET created_at=CURRENT_TIMESTAMP-INTERVAL '92 days' WHERE id=?", id);
        sendSpeaking(id, true).andExpect(status().isOk());
        expire(id, sends.find(id).orElseThrow().reviewSubmissionId(), "SPEAKING");
        jdbc.update("UPDATE examiner_fallback_sends SET closed_at=CURRENT_TIMESTAMP-INTERVAL '5 days' WHERE submission_id=?", id);
        sendSpeaking(id, true).andExpect(status().isOk());
        expire(id, sends.find(id).orElseThrow().reviewSubmissionId(), "SPEAKING");
        Instant cutoff = Instant.now().minusSeconds(90L * 86400);
        assertFalse(speaking.preparePurge(id, cutoff));
        org.springframework.test.util.ReflectionTestUtils.setField(speaking, "closedRetentionHours", 48);
        try {
            jdbc.update("UPDATE examiner_fallback_sends SET closed_at=CURRENT_TIMESTAMP-INTERVAL '47 hours' WHERE submission_id=? AND generation=2", id);
            assertFalse(speaking.preparePurge(id, cutoff));
            jdbc.update("UPDATE examiner_fallback_sends SET closed_at=CURRENT_TIMESTAMP-INTERVAL '49 hours' WHERE submission_id=? AND generation=2", id);
            assertTrue(speaking.preparePurge(id, cutoff));
            speaking.finishRecordingPurge(id);
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(speaking, "closedRetentionHours", 96);
        }
    }

    @Test void concurrentRecordingCleanersPrepareOnlyOneDurablePurge() throws Exception {
        UUID id = speech("INVALID_GRADE");
        sendSpeaking(id, true).andExpect(status().isOk());
        expire(id, sends.find(id).orElseThrow().reviewSubmissionId(), "SPEAKING");
        jdbc.update("UPDATE speaking_submissions SET created_at=CURRENT_TIMESTAMP-INTERVAL '100 days' WHERE id=?", id);
        jdbc.update("UPDATE examiner_fallback_sends SET closed_at=CURRENT_TIMESTAMP-INTERVAL '5 days' WHERE submission_id=?", id);
        var ready = new java.util.concurrent.CountDownLatch(1);
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> purge = () -> { ready.await(); return speaking.preparePurge(id, Instant.now().minusSeconds(90L * 86400)); };
            var first = workers.submit(purge);
            var second = workers.submit(purge);
            ready.countDown();
            assertNotEquals(first.get(10, java.util.concurrent.TimeUnit.SECONDS), second.get(10, java.util.concurrent.TimeUnit.SECONDS));
        }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM speaking_recording_purges WHERE submission_id=?", Integer.class, id));
        speaking.finishRecordingPurge(id);
    }

    @Test void aRefusedChargedSendCannotReuseItsRefundedDebit() throws Exception {
        UUID id = essay("INVALID_GRADE");
        doThrow(new LearningRequestException(409, "HUMAN_REVIEW_REJECTED", "Yêu cầu không hợp lệ.")).when(client).createReview(any());
        sendWriting(id).andExpect(status().isServiceUnavailable());
        var first = sends.find(id).orElseThrow();
        assertTrue(first.released());
        assertEquals(0, sends.count(user, first.day()));
        doAnswer(call -> ((HumanReviewClient.CreateReview) call.getArgument(0)).requestId()).when(client).createReview(any());
        sendWriting(id).andExpect(status().isOk());
        var second = sends.find(id).orElseThrow();
        assertEquals(2, second.generation());
        assertNotEquals(first.ledgerEntryId(), second.ledgerEntryId());
        assertEquals(1, sends.count(user, first.day()));
        assertEquals(1, refunds());
    }

    @Test void aFirstAcceptedSendFromAnOlderAssessmentCanExpireAfterARejectedGeneration() throws Exception {
        UUID id = essay("INVALID_GRADE");
        doThrow(new LearningRequestException(409, "HUMAN_REVIEW_REJECTED", "Yêu cầu không hợp lệ.")).when(client).createReview(any());
        sendWriting(id).andExpect(status().isServiceUnavailable());
        UUID legacyReview = UUID.randomUUID(), legacyJob = UUID.randomUUID();
        doReturn(legacyReview).when(client).createReview(any());
        sendWriting(id).andExpect(status().isOk());
        assertEquals(2, sends.find(id).orElseThrow().generation());
        expire(id, legacyJob, "WRITING");
        assertEquals("FAILED", essays.findOwned(id, user).orElseThrow().status().name());
        assertEquals(2, refunds());
        doAnswer(call -> ((HumanReviewClient.CreateReview) call.getArgument(0)).requestId()).when(client).createReview(any());
        sendWriting(id).andExpect(status().isOk());
        expire(id, legacyJob, "WRITING");
        assertEquals(3, sends.find(id).orElseThrow().generation());
        assertTrue(sends.find(id).orElseThrow().open());
        assertEquals(2, refunds());
    }

    @ParameterizedTest
    @ValueSource(strings = {"WRITING", "SPEAKING"})
    void anEarlyLegacyCompletionAfterARefusedSendIsRecordedOnce(String skill) throws Exception {
        boolean writing = "WRITING".equals(skill);
        UUID id = writing ? essay("INVALID_GRADE") : speech("INVALID_GRADE");
        var refusal = new LearningRequestException(409, "HUMAN_REVIEW_REJECTED", "Yêu cầu không hợp lệ.");
        if (writing) doThrow(refusal).when(client).createReview(any());
        else doThrow(refusal).when(client).createSpeakingReview(any());
        (writing ? sendWriting(id) : sendSpeaking(id, true)).andExpect(status().isServiceUnavailable());
        UUID legacyReview = UUID.randomUUID();
        org.mockito.stubbing.Answer<UUID> completeBeforeReply = call -> {
            for (int delivery = 0; delivery < 2; delivery++) {
                if (writing) writingResults.execute(result(id, legacyReview));
                else assertTrue(speakingResults.execute(result(id, legacyReview)));
            }
            assertNotNull(sends.find(id).orElseThrow().completedAt());
            return legacyReview;
        };
        if (writing) doAnswer(completeBeforeReply).when(client).createReview(any());
        else doAnswer(completeBeforeReply).when(client).createSpeakingReview(any());
        (writing ? sendWriting(id) : sendSpeaking(id, true)).andExpect(status().isOk());
        assertEquals(2, sends.find(id).orElseThrow().generation());
        assertEquals(legacyReview, sends.find(id).orElseThrow().reviewSubmissionId());
        if (writing) assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM human_review_outcomes WHERE submission_id=?", Integer.class, id));
        expire(id, UUID.randomUUID(), skill);
        assertEquals(1, refunds());
    }

    @ParameterizedTest
    @ValueSource(strings = {"WRITING", "SPEAKING"})
    void aPreviousCompletionCannotAttachToTheNextReservedSend(String skill) throws Exception {
        boolean writing = "WRITING".equals(skill);
        UUID id = writing ? essay("INVALID_GRADE") : speech("INVALID_GRADE");
        (writing ? sendWriting(id) : sendSpeaking(id, true)).andExpect(status().isOk());
        UUID previousReview = sends.find(id).orElseThrow().reviewSubmissionId();
        expire(id, previousReview, skill);
        org.mockito.stubbing.Answer<UUID> staleBeforeReply = call -> {
            if (writing) writingResults.execute(result(id, previousReview));
            else assertTrue(speakingResults.execute(result(id, previousReview)));
            assertNull(sends.find(id).orElseThrow().completedAt());
            assertNull(sends.find(id).orElseThrow().reviewSubmissionId());
            return writing ? ((HumanReviewClient.CreateReview) call.getArgument(0)).requestId()
                    : ((HumanReviewClient.CreateSpeakingReview) call.getArgument(0)).requestId();
        };
        if (writing) doAnswer(staleBeforeReply).when(client).createReview(any());
        else doAnswer(staleBeforeReply).when(client).createSpeakingReview(any());
        (writing ? sendWriting(id) : sendSpeaking(id, true)).andExpect(status().isOk());
        assertEquals(2, sends.find(id).orElseThrow().generation());
        assertNull(sends.find(id).orElseThrow().completedAt());
        assertEquals(1, refunds());
    }

    private int refunds() { return jdbc.queryForObject("SELECT count(*) FROM reward_grants WHERE user_id=? AND reason='AI_GRADING_REFUND'", Integer.class, user); }

    private void expire(UUID id, UUID job, String skill) throws Exception {
        var event = new com.ieltspath.events.assessment.GradingExpiryV1(UUID.randomUUID(),
                com.ieltspath.events.assessment.GradingExpiryV1.EVENT_TYPE, Instant.now(), user, null, job, id, skill);
        var properties = new org.springframework.amqp.core.MessageProperties();
        properties.setReceivedRoutingKey(com.ieltspath.events.assessment.GradingExpiryV1.EVENT_TYPE);
        properties.setMessageId(event.eventId().toString());
        expiryListener.onGradingExpiry(new org.springframework.amqp.core.Message(new com.fasterxml.jackson.databind.ObjectMapper()
                .findAndRegisterModules().writeValueAsBytes(event), properties));
    }

    private org.springframework.test.web.servlet.ResultActions cancel(UUID review) throws Exception {
        return mvc.perform(post("/api/learning/examiner-reviews/{id}/cancel", review)
                .with(jwt().jwt(token -> token.subject(user.toString())).authorities(new SimpleGrantedAuthority("ROLE_CUSTOMER"))));
    }

    UUID essay(String code) { return essay(code, 5); }
    UUID essay(String code, int pointCost) {
        var prompt = new EssayPrompt(UUID.randomUUID(), "Describe a journey.", "TASK_2", 50, null, null, null, List.of(), List.of());
        var submission = WritingSubmission.startFree(UUID.randomUUID(), user, UUID.randomUUID(), "word ".repeat(60), 60,
                prompt, pointCost, Instant.now());
        assertTrue(essays.save(submission));
        submission.fail(code);
        assertTrue(essays.save(submission));
        return submission.id();
    }
    UUID speech(String code) {
        UUID question = UUID.randomUUID();
        var recording = new SpeakingRecording(question, UUID.randomUUID(), 1, 1, 0, null, null, 0, null, null, "Describe a journey.");
        var submission = SpeakingSubmission.start(UUID.randomUUID(), user, UUID.randomUUID(), UUID.randomUUID(),
                SpeakingScope.FULL, 5, Instant.now(), List.of(recording), Instant.now());
        submission.attachRecording(question, 1, "speaking/recording.webm", "audio/webm", 100, 3000, Instant.now());
        submission.needsExaminer(code, Instant.now());
        speaking.save(submission);
        return submission.id();
    }
    org.springframework.test.web.servlet.ResultActions sendWriting(UUID id) throws Exception {
        return mvc.perform(post("/api/learning/writing-submissions/{id}/examiner-fallback", id)
                .with(jwt().jwt(token -> token.subject(user.toString())).authorities(new SimpleGrantedAuthority("ROLE_CUSTOMER"))));
    }
    org.springframework.test.web.servlet.ResultActions sendSpeaking(UUID id, boolean consent) throws Exception {
        return mvc.perform(post("/api/learning/speaking-practice/submissions/{id}/examiner-fallback", id)
                .contentType("application/json").content("{\"consent\":" + consent + "}")
                .with(jwt().jwt(token -> token.subject(user.toString())).authorities(new SimpleGrantedAuthority("ROLE_CUSTOMER"))));
    }
}
