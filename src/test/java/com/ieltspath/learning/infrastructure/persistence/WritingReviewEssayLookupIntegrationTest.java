package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How a Writing review finds the essays written for its open prompt, against the real tables. */
@SpringBootTest(properties = {
        "spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.open-in-view=false",
        "management.health.rabbit.enabled=false", "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"
})
@Testcontainers(disabledWithoutDocker = true)
class WritingReviewEssayLookupIntegrationTest {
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

    @Autowired WritingSubmissionRepository essays;
    @Autowired PracticeAttemptRepository attempts;
    @Autowired JdbcTemplate jdbc;

    private final UUID user = UUID.randomUUID();
    private final UUID point = UUID.randomUUID();
    private final UUID lesson = UUID.randomUUID();
    private final UUID questionVersion = UUID.randomUUID();
    private final UUID question = UUID.randomUUID();

    private PracticeAttempt attempt(UUID forUser) {
        PracticeAttempt attempt = PracticeAttempt.startFree(UUID.randomUUID(), forUser, point,
                Set.of(LearningSkill.WRITING), UUID.randomUUID(), UUID.randomUUID(), Instant.now());
        attempts.insert(attempt);
        return attempt;
    }

    private WritingGrade grade(WritingGrade.Judgment judgment) {
        var item = new WritingGrade.ChecklistJudgment("AGREE", point, judgment, "I has a dog", "Agreement", "I have a dog");
        return new WritingGrade(List.of(), List.of(), "ok", null).withChecklist(List.of(item), "I have a dog.");
    }

    /** An essay of the attempt that went through grading and payment, graded with the given result. */
    private WritingSubmission graded(UUID forUser, PracticeAttempt attempt, UUID forQuestionVersion,
                                     WritingGrade.Judgment judgment) {
        var prompt = new EssayPrompt(forQuestionVersion, "Write one sentence", "SHORT", 5, null, null, null, List.of(),
                List.of(point), question);
        WritingSubmission essay = WritingSubmission.startPractice(UUID.randomUUID(), forUser, lesson, attempt.id(),
                UUID.randomUUID(), "I has a dog.", 4, prompt, 0, Instant.now());
        essays.save(essay);
        essay.recordGrade(grade(judgment));
        essays.save(essay);
        essay.markGraded(null);
        essays.save(essay);
        return essay;
    }

    private void backdate(WritingSubmission essay, int secondsAgo) {
        jdbc.update("UPDATE lesson_writing_submissions SET graded_at = now() - make_interval(secs => ?) WHERE id = ?",
                secondsAgo, essay.id());
    }

    @Test
    void theFirstGradedEssayOfTheQuestionDecidesAndALaterRevisionDoesNot() {
        PracticeAttempt attempt = attempt(user);
        WritingSubmission first = graded(user, attempt, questionVersion, WritingGrade.Judgment.FAIL);
        WritingSubmission later = graded(user, attempt, questionVersion, WritingGrade.Judgment.PASS);
        backdate(first, 120);
        backdate(later, 60);

        var found = essays.firstGradedForPractice(user, attempt.id(), questionVersion);

        assertTrue(found.isPresent());
        assertEquals(first.id(), found.get().id());
        assertEquals(Boolean.FALSE, found.get().passed());
    }

    @Test
    void anEssayStillGradingOfAnotherQuestionOrOfAnotherLearnerIsNotFound() {
        PracticeAttempt attempt = attempt(user);
        graded(user, attempt, UUID.randomUUID(), WritingGrade.Judgment.PASS);
        var prompt = new EssayPrompt(questionVersion, "Write one sentence", "SHORT", 5, null, null, null, List.of(),
                List.of(point), question);
        essays.save(WritingSubmission.startPractice(UUID.randomUUID(), user, lesson, attempt.id(), UUID.randomUUID(),
                "I has a dog.", 4, prompt, 0, Instant.now()));

        assertTrue(essays.firstGradedForPractice(user, attempt.id(), questionVersion).isEmpty(), "still grading");
        assertTrue(essays.firstGradedForPractice(UUID.randomUUID(), attempt.id(), questionVersion).isEmpty());
    }

    @Test
    void theNewestFailedSetOfAReviewNamesTheEssayThatFailedIt() {
        PracticeAttempt attempt = attempt(user);
        WritingSubmission failedEssay = graded(user, attempt, questionVersion, WritingGrade.Judgment.FAIL);
        UUID review = UUID.randomUUID();
        jdbc.update("INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status, skill, trigger_kind, "
                + "blocking, stage) VALUES (?, ?, ?, ?, 'PENDING', 'WRITING', 'WRITING_CRITERION', TRUE, 'THEORY')",
                review, user, point, lesson);
        jdbc.update("INSERT INTO review_sets (id, review_item_id, user_id, package_id, package_version_id, submitted_at, "
                + "passed, request_id, correct_count, total_count) VALUES (?, ?, ?, ?, ?, now(), FALSE, ?, 0, 1)",
                UUID.randomUUID(), review, user, attempt.packageId(), attempt.packageVersionId(), UUID.randomUUID());

        Optional<WritingSubmission> found = essays.latestFailedForReview(user, review);

        assertTrue(found.isPresent());
        assertEquals(failedEssay.id(), found.get().id());
        assertTrue(essays.latestFailedForReview(UUID.randomUUID(), review).isEmpty(), "another learner");
    }

    @Test
    void aReviewWhoseSetsAllPassedOrWereNeverAnsweredHasNoFailedEssay() {
        PracticeAttempt attempt = attempt(user);
        graded(user, attempt, questionVersion, WritingGrade.Judgment.PASS);
        UUID review = UUID.randomUUID();
        jdbc.update("INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status, skill, trigger_kind, "
                + "blocking, stage) VALUES (?, ?, ?, ?, 'PENDING', 'WRITING', 'WRITING_CRITERION', FALSE, 'PRACTICE')",
                review, user, point, lesson);
        jdbc.update("INSERT INTO review_sets (id, review_item_id, user_id, package_id, package_version_id, submitted_at, "
                + "passed, request_id, correct_count, total_count) VALUES (?, ?, ?, ?, ?, now(), TRUE, ?, 1, 1)",
                UUID.randomUUID(), review, user, attempt.packageId(), attempt.packageVersionId(), UUID.randomUUID());
        jdbc.update("INSERT INTO review_sets (id, review_item_id, user_id, package_id, package_version_id) "
                + "VALUES (?, ?, ?, ?, ?)", UUID.randomUUID(), review, user, UUID.randomUUID(), UUID.randomUUID());

        assertTrue(essays.latestFailedForReview(user, review).isEmpty());
    }
}
