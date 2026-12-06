package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingHumanReviewRequestRepository;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingGradingMode;
import com.ieltspath.learning.domain.speaking.vo.SpeakingRecording;
import com.ieltspath.learning.domain.speaking.vo.SpeakingScope;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {"spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "spring.rabbitmq.listener.simple.auto-startup=false", "learning.messaging.consumer-enabled=false",
        "learning.mastery.backfill-on-startup=false", "learning.league.close-enabled=false",
        "learning.rewards.relay-enabled=false", "app.auth.internal-jwt-issuer=urn:test:gateway",
        "app.auth.internal-jwt-secret=dGVzdC1vbmx5LWludGVybmFsLWp3dC1zaWduaW5nLWtleQ=="})
class JdbcSpeakingSubmissionRepositoryTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired SpeakingSubmissionRepository repository;
    @Autowired SpeakingHumanReviewRequestRepository requests;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    private static SpeakingSubmission submission(UUID userId, UUID requestId, UUID... questions) {
        List<SpeakingRecording> expected = new java.util.ArrayList<>();
        for (int index = 0; index < questions.length; index++) {
            expected.add(SpeakingRecording.expected(questions[index], UUID.randomUUID(), 1, index + 1));
        }
        return SpeakingSubmission.start(UUID.randomUUID(), userId, requestId, UUID.randomUUID(), SpeakingScope.PART, 5,
                NOW, expected, NOW);
    }

    @Test
    void savesASubmissionWithItsEmptyRecordingsAndReadsItBack() {
        UUID user = UUID.randomUUID();
        UUID q1 = UUID.randomUUID();
        UUID q2 = UUID.randomUUID();
        SpeakingSubmission saved = submission(user, UUID.randomUUID(), q1, q2);
        repository.save(saved);

        SpeakingSubmission found = repository.findOwned(saved.id(), user).orElseThrow();

        assertFalse(saved.isNew());
        assertEquals(SpeakingSubmissionStatus.UPLOADING, found.status());
        assertEquals(SpeakingScope.PART, found.scope());
        assertEquals(5, found.pointCost());
        assertEquals(List.of(q1, q2), found.recordings().stream().map(SpeakingRecording::questionVersionId).toList());
        assertTrue(found.recordings().stream().noneMatch(SpeakingRecording::isUploaded));
        assertEquals(saved.requestId(), repository.findByRequestId(saved.requestId()).orElseThrow().requestId());
    }

    @Test
    void aSubmissionIsVisibleOnlyToItsOwner() {
        SpeakingSubmission saved = submission(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        repository.save(saved);

        assertTrue(repository.findOwned(saved.id(), UUID.randomUUID()).isEmpty());
    }

    @Test
    void savesUploadedRecordingsAndTheQueuedState() {
        UUID user = UUID.randomUUID();
        UUID q1 = UUID.randomUUID();
        SpeakingSubmission saved = submission(user, UUID.randomUUID(), q1);
        repository.save(saved);

        SpeakingSubmission loaded = repository.findForUpdate(saved.id()).orElseThrow();
        loaded.attachRecording(q1, 1, "practice/" + user + "/2026-11-04_" + saved.id() + "/part1_q01.wav", "audio/wav",
                32000, 4000, NOW);
        loaded.complete(NOW.plusSeconds(1));
        repository.save(loaded);

        SpeakingSubmission found = repository.findOwned(saved.id(), user).orElseThrow();
        SpeakingRecording recording = found.recordings().get(0);
        assertEquals(SpeakingSubmissionStatus.QUEUED, found.status());
        assertEquals(NOW.plusSeconds(1), found.queuedAt());
        assertTrue(recording.isUploaded());
        assertEquals("audio/wav", recording.contentType());
        assertEquals(32000, recording.sizeBytes());
        assertEquals(4000, recording.durationMs());
        assertEquals(1, recording.attempt());
    }

    @Test
    void aRecordingWithoutDurationReadsBackAsNull() {
        UUID user = UUID.randomUUID();
        UUID q1 = UUID.randomUUID();
        SpeakingSubmission saved = submission(user, UUID.randomUUID(), q1);
        repository.save(saved);
        SpeakingSubmission loaded = repository.findForUpdate(saved.id()).orElseThrow();
        loaded.attachRecording(q1, 1, "practice/x/part1_q01.wav", "audio/wav", 10, null, NOW);
        repository.save(loaded);

        assertNull(repository.findOwned(saved.id(), user).orElseThrow().recordings().get(0).durationMs());
    }

    @Test
    void findsOnlyTheSubmissionsStillWaiting() {
        UUID user = UUID.randomUUID();
        SpeakingSubmission abandoned = submission(user, UUID.randomUUID(), UUID.randomUUID());
        repository.save(abandoned);
        abandoned.abandon(NOW);
        repository.save(abandoned);
        SpeakingSubmission waiting = submission(user, UUID.randomUUID(), UUID.randomUUID());
        repository.save(waiting);

        List<SpeakingSubmission> active = repository.findActive(user);

        assertEquals(List.of(waiting.id()), active.stream().map(SpeakingSubmission::id).toList());
    }

    @Test
    void theDatabaseRefusesASecondWaitingSubmissionOfTheSameLearner() {
        UUID user = UUID.randomUUID();
        repository.save(submission(user, UUID.randomUUID(), UUID.randomUUID()));

        assertThrows(DataIntegrityViolationException.class,
                () -> repository.save(submission(user, UUID.randomUUID(), UUID.randomUUID())));
    }

    @Test
    void theDatabaseRefusesTheSameRequestIdTwice() {
        UUID requestId = UUID.randomUUID();
        repository.save(submission(UUID.randomUUID(), requestId, UUID.randomUUID()));

        assertThrows(DataIntegrityViolationException.class,
                () -> repository.save(submission(UUID.randomUUID(), requestId, UUID.randomUUID())));
    }

    @Test
    void keepsTheFirstGradingContextSavedForASubmission() {
        SpeakingSubmission saved = submission(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        repository.save(saved);
        assertTrue(repository.findGradingContext(saved.id()).isEmpty());

        repository.saveGradingContext(saved.id(), "{\"errorTypes\":[]}");
        repository.saveGradingContext(saved.id(), "{\"errorTypes\":[1]}");

        // jsonb prints a space after the colon.
        assertEquals("{\"errorTypes\": []}", repository.findGradingContext(saved.id()).orElseThrow());
    }
    @Test
    void aSubmissionOfAPracticeAttemptKeepsItsLessonAndAttemptAndIsFoundAsTheNewestOfThatAttempt() {
        UUID user = UUID.randomUUID();
        UUID lesson = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        SpeakingSubmission older = submission(user, UUID.randomUUID(), UUID.randomUUID()).forPracticeAttempt(lesson, attempt);
        UUID other = UUID.randomUUID();
        SpeakingSubmission free = submission(other, UUID.randomUUID(), UUID.randomUUID());
        repository.save(older);
        repository.save(free);
        older.abandon(NOW.plusSeconds(1));
        repository.save(older);
        SpeakingSubmission newer = SpeakingSubmission.start(UUID.randomUUID(), user, UUID.randomUUID(), UUID.randomUUID(),
                SpeakingScope.FULL, 5, NOW.plusSeconds(60), List.of(SpeakingRecording.expected(UUID.randomUUID(),
                UUID.randomUUID(), 1, 1)), NOW.plusSeconds(60)).forPracticeAttempt(lesson, attempt);
        repository.save(newer);

        SpeakingSubmission found = repository.findLatestForAttempt(user, attempt).orElseThrow();

        assertEquals(newer.id(), found.id());
        assertEquals(lesson, found.lessonId());
        assertEquals(attempt, found.practiceAttemptId());
        assertNull(repository.findOwned(free.id(), other).orElseThrow().practiceAttemptId());
        assertTrue(repository.findLatestForAttempt(UUID.randomUUID(), attempt).isEmpty());
    }

    @Test
    void aLessonWithoutAnAttemptIsRefusedByTheDatabase() {
        SpeakingSubmission half = submission(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
                .withCourseContext(UUID.randomUUID(), null);

        assertThrows(DataIntegrityViolationException.class, () -> repository.save(half));
    }

    private static SpeakingSubmission uploadedForExaminer(UUID user, UUID packageVersion, UUID question) {
        SpeakingSubmission examiner = SpeakingSubmission.start(UUID.randomUUID(), user, UUID.randomUUID(), packageVersion,
                SpeakingScope.PART, 0, NOW, List.of(SpeakingRecording.expected(question, UUID.randomUUID(), 1, 1,
                        "Do you work or study?")), NOW).withGradingMode(SpeakingGradingMode.EXAMINER);
        examiner.attachRecording(question, 1, "practice/" + user + "/2026-12-02_" + examiner.id() + "/part1_q01.wav",
                "audio/wav", 32000, 4000, NOW);
        return examiner;
    }

    @Test
    void anExaminerSubmissionWaitsForItsExaminerWithoutBlockingTheLearnerOrBeingQueuedForTheAi() {
        UUID user = UUID.randomUUID();
        UUID packageVersion = UUID.randomUUID();
        SpeakingSubmission examiner = uploadedForExaminer(user, packageVersion, UUID.randomUUID());
        repository.save(examiner);
        assertEquals(SpeakingGradingMode.EXAMINER, repository.findOwned(examiner.id(), user).orElseThrow().gradingMode());
        assertEquals(1, repository.findActive(user).size());

        SpeakingSubmission loaded = repository.findForUpdate(examiner.id()).orElseThrow();
        loaded.awaitExaminer(NOW.plusSeconds(1));
        repository.save(loaded);

        SpeakingSubmission waiting = repository.findOwned(examiner.id(), user).orElseThrow();
        assertEquals(SpeakingSubmissionStatus.AWAITING_EXAMINER, waiting.status());
        assertEquals(SpeakingGradingMode.EXAMINER, waiting.gradingMode());
        assertTrue(repository.findActive(user).isEmpty());
        assertEquals(List.of(examiner.id()), repository.findAwaitingExaminer(user, packageVersion).stream()
                .map(SpeakingSubmission::id).toList());
        assertTrue(repository.findAwaitingExaminer(user, UUID.randomUUID()).isEmpty());
        assertTrue(repository.claimNext(NOW.plusSeconds(3600), NOW.plusSeconds(3600), 3).isEmpty());
    }

    @Test
    void aSubmissionOnlyWaitsForAnExaminerWhenItIsAnExaminerSubmission() {
        SpeakingSubmission ai = submission(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        repository.save(ai);

        assertEquals(SpeakingGradingMode.AI, repository.findOwned(ai.id(), ai.userId()).orElseThrow().gradingMode());
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("UPDATE speaking_submissions SET status = 'AWAITING_EXAMINER' WHERE id = ?", ai.id()));
    }

    @Test
    void anAnswerWaitingForItsExaminerIsKeptLongerThanTheOthersByTheCleanup() {
        UUID user = UUID.randomUUID();
        Instant old = NOW.minus(java.time.Duration.ofDays(100));
        SpeakingSubmission plain = SpeakingSubmission.start(UUID.randomUUID(), user, UUID.randomUUID(), UUID.randomUUID(),
                SpeakingScope.PART, 5, old, List.of(SpeakingRecording.expected(UUID.randomUUID(), UUID.randomUUID(), 1, 1)), old);
        SpeakingSubmission waiting = uploadedForExaminer(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        repository.save(plain);
        repository.save(waiting);
        SpeakingSubmission loaded = repository.findForUpdate(waiting.id()).orElseThrow();
        loaded.awaitExaminer(NOW);
        repository.save(loaded);
        // Both are past the cutoff; only the one not waiting for an examiner is due, the other is kept 30 days longer.
        java.time.Instant cutoff = NOW.plusSeconds(1);

        List<UUID> due = repository.findExpiredBefore(cutoff, 100).stream().map(SpeakingSubmission::id).toList();

        assertTrue(due.contains(plain.id()));
        assertFalse(due.contains(waiting.id()));
    }

    @Test
    void remembersTheFirstReviewRequestOfASubmissionAndListsTheLearnersNewestFirst() {
        UUID user = UUID.randomUUID();
        SpeakingSubmission first = uploadedForExaminer(user, UUID.randomUUID(), UUID.randomUUID());
        SpeakingSubmission second = uploadedForExaminer(user, UUID.randomUUID(), UUID.randomUUID());
        // A learner has one active submission: the first is handed to its examiner before the second is opened.
        repository.save(first);
        SpeakingSubmission handedOver = repository.findForUpdate(first.id()).orElseThrow();
        handedOver.awaitExaminer(NOW.plusSeconds(1));
        repository.save(handedOver);
        repository.save(second);
        UUID firstReview = UUID.randomUUID();
        UUID secondReview = UUID.randomUUID();

        assertTrue(requests.insert(first.id(), user, firstReview));
        assertFalse(requests.insert(first.id(), user, UUID.randomUUID()));
        assertTrue(requests.insert(second.id(), user, secondReview));

        assertEquals(firstReview, requests.findReviewId(first.id()).orElseThrow());
        assertEquals(first.id(), requests.findSubmissionId(firstReview, user).orElseThrow());
        assertTrue(requests.findSubmissionId(firstReview, UUID.randomUUID()).isEmpty());
        var listed = requests.findByUser(user, 10, 0);
        assertEquals(List.of(secondReview, firstReview), listed.stream().map(row -> row.reviewSubmissionId()).toList());
        assertEquals(1, listed.getFirst().recordingCount());
        assertEquals("PART", listed.getFirst().scope());
    }
}
