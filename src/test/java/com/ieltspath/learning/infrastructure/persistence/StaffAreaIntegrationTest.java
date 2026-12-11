package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.application.mastery.service.QuestionEvents;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.staff.service.FlagDetector;
import com.ieltspath.learning.application.staff.service.WorkItemSync;
import com.ieltspath.learning.application.staff.usecase.StaffWorkUseCase.UpdateWork;
import com.ieltspath.learning.application.staff.usecase.StaffWorkUseCase;
import com.ieltspath.learning.domain.mastery.vo.QuestionAttemptEvent;
import com.ieltspath.learning.domain.mastery.vo.QuestionEventSource;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.FlagKind;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.FlagStatus;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.Queue;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkKind;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Anomaly flags and the Examiner work queue, against real PostgreSQL. */
@SpringBootTest(properties = {
        "spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.open-in-view=false",
        "management.health.rabbit.enabled=false", "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"
})
@Testcontainers(disabledWithoutDocker = true)
class StaffAreaIntegrationTest {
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
    @Autowired QuestionEvents events;
    @Autowired FlagDetector detector;
    @Autowired WorkItemSync sync;
    @Autowired StaffWorkUseCase work;
    @Autowired com.ieltspath.learning.domain.staff.repository.StaffInsightRepository staffRepository;
    @Autowired com.ieltspath.learning.infrastructure.scheduler.WorkItemSyncJob job;
    @Autowired javax.sql.DataSource dataSource;
    @MockitoBean LearningContentClient content;

    private static final Set<Queue> EXAMINER = EnumSet.of(Queue.EXAMINER);

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE learner_flags, work_items, content_gap_signals, remediation_flags, diagnostic_probes, "
                + "diagnostic_sessions, question_attempt_events, lesson_writing_submissions, review_items CASCADE");
        when(content.getTopicSequence()).thenReturn(List.of());
    }

    private QuestionAttemptEvent event(UUID user, UUID question, boolean correct, Long duration, boolean first) {
        return QuestionAttemptEvent.of(user, question, List.of(UUID.randomUUID()), correct, duration, null,
                QuestionEventSource.PRACTICE_SET, UUID.randomUUID(), first);
    }

    private int flags(UUID user, FlagKind kind) {
        return jdbc.queryForObject("SELECT count(*) FROM learner_flags WHERE user_id = ? AND kind = ?", Integer.class,
                user, kind.name());
    }

    @Test
    void workItemSearchUsesTheSamePredicateForRowsAndTotalsBeforePaging() {
        UUID matching = new UUID(0xABCDEF1200000000L, 1L);
        UUID otherMatching = new UUID(0xABCDEF1200000000L, 2L);
        for (UUID ref : List.of(matching, otherMatching, UUID.randomUUID())) {
            jdbc.update("INSERT INTO work_items (id, queue, kind, subject_ref, status) VALUES (?, 'EXAMINER', 'LEARNER_FLAG', ?, 'OPEN')",
                    UUID.randomUUID(), ref);
        }
        var first = staffRepository.workItems(EXAMINER, null, WorkKind.LEARNER_FLAG, true, 0, 1, "  ABCDEF12  ");
        var second = staffRepository.workItems(EXAMINER, null, WorkKind.LEARNER_FLAG, true, 1, 1, "abcdef12");
        assertEquals(1, first.size());
        assertEquals(1, second.size());
        assertNotEquals(first.getFirst().id(), second.getFirst().id());
        assertEquals(2, staffRepository.countWorkItems(EXAMINER, null, WorkKind.LEARNER_FLAG, true, "abcdef12"));
        assertEquals(2, work.listPageWithSubjects(EXAMINER, null, null, WorkKind.LEARNER_FLAG, true, 0, 1, "abcdef12").totalElements());
        assertEquals(0, staffRepository.countWorkItems(EXAMINER, WorkStatus.DONE, null, false, "abcdef12"));
        assertEquals(0, staffRepository.countWorkItems(EXAMINER, null, null, false, "%_"));
        assertEquals(0, staffRepository.countWorkItems(Set.of(), null, null, false, "abcdef12"));
        assertEquals(3, staffRepository.countWorkItems(EXAMINER, null, null, false, " "));
        assertEquals(1, staffRepository.countWorkItems(EXAMINER, null, null, false, first.getFirst().id().toString()));
    }

    @Test
    void aFastAndAccurateDayRaisesOneFlagAndIsNotRaisedAgainWhileItIsRecent() {
        UUID user = UUID.randomUUID();
        List<QuestionAttemptEvent> batch = new ArrayList<>();
        for (int index = 0; index < 10; index++) batch.add(event(user, UUID.randomUUID(), true, 1500L, true));
        events.record(batch);

        assertEquals(1, flags(user, FlagKind.TOO_FAST_HIGH_SCORE));
        assertEquals(0, flags(user, FlagKind.BURST_SUBMISSIONS));
        assertTrue(detector.check(user).isEmpty(), "already flagged recently");
        assertEquals(1, flags(user, FlagKind.TOO_FAST_HIGH_SCORE));
    }

    @Test
    void moreThanThirtySubmissionsInTenMinutesIsABurstAndOnlyTheWritingLearnerIsChecked() {
        UUID user = UUID.randomUUID();
        UUID bystander = UUID.randomUUID();
        List<QuestionAttemptEvent> batch = new ArrayList<>();
        for (int index = 0; index < 31; index++) batch.add(event(user, UUID.randomUUID(), index % 2 == 0, null, true));
        events.record(batch);

        assertEquals(1, flags(user, FlagKind.BURST_SUBMISSIONS));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM learner_flags WHERE user_id = ?", Integer.class,
                bystander));
    }

    @Test
    void anEssayAnotherLearnerAlsoSentIsFlaggedAsADuplicate() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        String hash = com.ieltspath.learning.domain.staff.service.AnomalyRules.essayHash("Same essay text");
        essay(first, hash);
        assertTrue(detector.check(first).isEmpty(), "nobody else sent it yet");
        essay(second, hash);

        assertEquals(List.of(FlagKind.DUPLICATE_ESSAY), detector.check(second));
        assertEquals(1, flags(second, FlagKind.DUPLICATE_ESSAY));
    }

    private void essay(UUID user, String hash) {
        jdbc.update("""
                INSERT INTO lesson_writing_submissions (id, user_id, lesson_id, block_id, question_version_id,
                knowledge_point_ids, request_id, essay_text, word_count, prompt_snapshot, status, point_cost,
                grading_started_at, submitted_at, essay_hash)
                VALUES (?, ?, ?, ?, ?, ARRAY[]::uuid[], ?, 'x', 1, '{}'::jsonb, 'GRADING', 3, now(), now(), ?)
                """, UUID.randomUUID(), user, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), hash);
    }

    /** A row left by the content author queue, which no longer exists; its data stays but is never loaded. */
    private UUID legacyContentAuthorItem(UUID subjectUser, boolean noteVisible) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO work_items (id, queue, kind, subject_user_id, subject_ref, note, "
                + "note_visible_to_learner) VALUES (?, 'CONTENT_AUTHOR', 'CONTENT_GAP', ?, ?, 'old note', ?)", id,
                subjectUser, UUID.randomUUID(), noteVisible);
        return id;
    }

    @Test
    void syncMakesOneItemPerSourceForTheExaminerQueue() {
        UUID user = UUID.randomUUID();
        UUID course = UUID.randomUUID();
        UUID review = UUID.randomUUID();
        jdbc.update("INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status, skill) "
                + "VALUES (?, ?, ?, ?, 'PENDING', 'READING')", review, user, UUID.randomUUID(), UUID.randomUUID());
        jdbc.update("INSERT INTO remediation_flags (id, user_id, course_id, topic_id, kind, source_attempt_id, "
                + "review_ids) VALUES (?, ?, ?, ?, 'MID_COURSE', ?, ARRAY[?]::uuid[])", UUID.randomUUID(), user, course,
                UUID.randomUUID(), UUID.randomUUID(), review);
        jdbc.update("INSERT INTO learner_flags (id, user_id, kind, evidence) VALUES (?, ?, 'BURST_SUBMISSIONS', "
                + "'{}'::jsonb)", UUID.randomUUID(), user);

        assertEquals(2, sync.sync());
        assertEquals(0, sync.sync(), "syncing again adds nothing");

        assertEquals(Set.of(WorkKind.MID_COURSE_REMEDIATION, WorkKind.LEARNER_FLAG),
                work.list(EXAMINER, null, null).stream().map(item -> item.kind())
                        .collect(java.util.stream.Collectors.toSet()));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM work_items WHERE queue <> 'EXAMINER'", Integer.class),
                "a sync makes nothing outside the Examiner queue");
        verifyNoInteractions(content);
    }

    @Test
    void rowsOfTheRemovedContentAuthorQueueAreNeverLoaded() {
        UUID user = UUID.randomUUID();
        UUID legacy = legacyContentAuthorItem(user, true);
        jdbc.update("INSERT INTO learner_flags (id, user_id, kind, evidence) VALUES (?, ?, 'BURST_SUBMISSIONS', "
                + "'{}'::jsonb)", UUID.randomUUID(), user);
        sync.sync();

        assertEquals(List.of(WorkKind.LEARNER_FLAG), work.list(EXAMINER, null, null).stream()
                .map(item -> item.kind()).toList());
        assertEquals(1, work.listPageWithSubjects(EXAMINER, null, null, null, false, 0, 25).totalElements());
        assertEquals(1, staffRepository.openWorkItemsOf(user).size());
        assertEquals(List.of(), work.notesFor(user), "an old note of the removed queue is not shown to the learner");
        assertTrue(staffRepository.findWorkItem(legacy).isEmpty());
        assertEquals(404, assertThrows(LearningRequestException.class, () -> work.update(EXAMINER, UUID.randomUUID(),
                legacy, new UpdateWork(WorkStatus.DONE, null, null, null, null))).getStatus());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM work_items WHERE id = ?", Integer.class, legacy),
                "the row itself stays");
    }

    @Test
    void workItemPagesAreStableAndCountTheSameFilteredRows() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        jdbc.update("INSERT INTO work_items (id, queue, kind, subject_ref, status, created_at) "
                        + "VALUES (?, 'EXAMINER', 'LEARNER_FLAG', ?, 'OPEN', '2026-01-01T00:00:00Z'), "
                        + "(?, 'EXAMINER', 'LEARNER_FLAG', ?, 'IN_PROGRESS', '2026-01-01T00:00:00Z')",
                UUID.randomUUID(), first, UUID.randomUUID(), second);
        jdbc.update("INSERT INTO work_items (id, queue, kind, subject_ref, status) "
                        + "VALUES (?, 'EXAMINER', 'LEARNER_FLAG', ?, 'DONE')", UUID.randomUUID(), UUID.randomUUID());

        var queues = Set.of(Queue.EXAMINER);
        var pageOne = staffRepository.workItems(queues, null, WorkKind.LEARNER_FLAG, true, 0, 1);
        var pageTwo = staffRepository.workItems(queues, null, WorkKind.LEARNER_FLAG, true, 1, 1);

        assertEquals(2, staffRepository.countWorkItems(queues, null, WorkKind.LEARNER_FLAG, true));
        assertEquals(1, pageOne.size());
        assertEquals(1, pageTwo.size());
        assertNotEquals(pageOne.getFirst().id(), pageTwo.getFirst().id());
    }

    @Test
    void staffTakeAnItemRecordTheResultAndShowANoteToTheLearner() {
        UUID user = UUID.randomUUID();
        UUID staff = UUID.randomUUID();
        UUID flag = UUID.randomUUID();
        jdbc.update("INSERT INTO learner_flags (id, user_id, kind, evidence) VALUES (?, ?, 'DUPLICATE_ESSAY', "
                + "'{}'::jsonb)", flag, user);
        sync.sync();
        var item = work.list(EXAMINER, null, null).getFirst();

        var taken = work.update(EXAMINER, staff, item.id(), new UpdateWork(WorkStatus.IN_PROGRESS, "called", null,
                null, null));
        assertEquals(staff, taken.assigneeId());
        assertEquals("called", taken.action());
        assertEquals(List.of(), work.notesFor(user));

        assertEquals(422, assertThrows(LearningRequestException.class, () -> work.update(EXAMINER, staff, item.id(),
                new UpdateWork(null, null, null, " ", true))).getStatus());
        var done = work.update(EXAMINER, staff, item.id(), new UpdateWork(WorkStatus.DONE, null, "warned", "Please write your own essay.", true));
        assertEquals(WorkStatus.DONE, done.status());
        assertEquals(List.of("Please write your own essay."), work.notesFor(user).stream().map(n -> n.note()).toList());
        assertEquals(0, sync.sync(), "finished work is not reopened by a later sync");

        var reviewed = work.reviewFlag(staff, flag, FlagStatus.CONFIRMED, "same text as another learner");
        assertEquals(FlagStatus.CONFIRMED, reviewed.status());
        assertEquals(staff, reviewed.reviewedBy());
        assertEquals(422, assertThrows(LearningRequestException.class,
                () -> work.reviewFlag(staff, flag, FlagStatus.OPEN, null)).getStatus());
        assertEquals(404, assertThrows(LearningRequestException.class,
                () -> work.reviewFlag(staff, UUID.randomUUID(), FlagStatus.DISMISSED, null)).getStatus());
    }

    private void flagFor(UUID user) {
        jdbc.update("INSERT INTO learner_flags (id, user_id, kind, evidence) VALUES (?, ?, 'BURST_SUBMISSIONS', "
                + "'{}'::jsonb)", UUID.randomUUID(), user);
    }

    @Test
    void theScheduledRoundAddsNewItemsOnceAndYieldsToAnotherInstanceHoldingTheLock() throws Exception {
        flagFor(UUID.randomUUID());

        assertEquals(1, job.runOnce());
        assertEquals(0, job.runOnce(), "nothing new the second time");
        assertEquals(1, work.list(EXAMINER, null, null).size());

        flagFor(UUID.randomUUID());
        try (var other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            try (var statement = other.createStatement()) {
                statement.execute("SELECT pg_advisory_xact_lock(hashtext('learning:work-item-sync'))");
                assertEquals(-1, job.runOnce(), "another instance is running a round");
            }
            other.rollback();
        }
        assertEquals(1, job.runOnce(), "the skipped round is made up for by the next one");
    }
}
