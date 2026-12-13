package com.ieltspath.learning.infrastructure.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.assessment.command.AssessmentResult;
import com.ieltspath.learning.application.assessment.command.AssessmentResult.ItemResult;
import com.ieltspath.learning.application.assessment.command.AssessmentResult.KnowledgePointJudgment;
import com.ieltspath.learning.application.assessment.usecase.ApplyAssessmentResultUseCase;
import com.ieltspath.learning.application.assessment.usecase.GetCourseScoreUseCase;
import com.ieltspath.learning.application.practice.usecase.ListPracticeTestsUseCase;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.curriculum.vo.TopicStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.writing.repository.SubmissionHistoryRepository;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {"spring.config.import=", "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false", "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.open-in-view=false",
        "management.health.rabbit.enabled=false", "learning.messaging.consumer-enabled=false",
        "app.auth.internal-jwt-issuer=urn:test:gateway"})
@Testcontainers
class DelayedAssessmentResultIntegrationTest {
    @Container static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");
    private static final byte[] KEY = new byte[32];
    static { new SecureRandom().nextBytes(KEY); }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
        r.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(KEY));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired ApplyAssessmentResultUseCase apply;
    @Autowired LearnerCurriculumRepository curricula;
    @Autowired SubmissionHistoryRepository history;
    @Autowired GetCourseScoreUseCase courseScore;
    @Autowired ListPracticeTestsUseCase practiceTests;
    @Autowired ObjectMapper json;
    @MockitoBean LearningContentClient content;

    private final UUID user = UUID.randomUUID(), course = UUID.randomUUID(), topic = UUID.randomUUID(),
            nextTopic = UUID.randomUUID(), lesson = UUID.randomUUID(), version = UUID.randomUUID(),
            oldPoint = UUID.randomUUID(), essayPoint = UUID.randomUUID(), finalPoint = UUID.randomUUID();
    private final Instant completed = Instant.now().plusSeconds(60);

    @BeforeEach void seed() {
        jdbc.update("INSERT INTO course_milestone_counts(course_id,milestone_count) VALUES (?,0)", course);
        jdbc.update("""
                INSERT INTO topic_progress(user_id,topic_id,course_id,sequence_order,skill,skills,has_topic_test)
                VALUES (?,?,?,1,'READING',ARRAY['READING'],true),(?,?,?,2,'READING',ARRAY['READING'],false)
                """, user, topic, course, user, nextTopic, course);
        for (UUID point : List.of(oldPoint, essayPoint, finalPoint)) {
            jdbc.update("INSERT INTO knowledge_point_catalog(kp_id,topic_id,has_practice_set,skill) VALUES (?,?,true,?)",
                    point, topic, point.equals(essayPoint) ? "WRITING" : "READING");
        }
        jdbc.update("""
                INSERT INTO lesson_progress(user_id,lesson_id,topic_id,lesson_sort_order,knowledge_point_ids,completed_at)
                VALUES (?,?,?,1,ARRAY[?,?,?]::uuid[],now())
                """, user, lesson, topic, oldPoint, essayPoint, finalPoint);
        assignTopic();
    }

    @Test void partialFinishesTheTopicAndFinalScoreUpdatesBothStoredPercentagesOnce() {
        UUID attempt = UUID.randomUUID(), question = UUID.randomUUID();
        var initial = topicResult(attempt, 1, true, List.of(item(question, true, oldPoint)));
        apply.execute(initial);
        assertEquals(TopicStatus.COMPLETED, curricula.find(user).status(topic));
        assertEquals(TopicStatus.IN_PROGRESS, curricula.find(user).status(nextTopic));
        assertEquals(0, flags("MID_COURSE"));
        var entry = history.findCourse(user, 20, 0).getFirst();
        assertNull(entry.percent());
        assertTrue(json.valueToTree(entry).path("awaitingExaminer").asBoolean());
        int badges = count("SELECT count(*) FROM learner_badges WHERE user_id=?", user);
        apply.execute(initial);

        var finalResult = topicResult(attempt, 2, false, List.of(item(question, true, oldPoint),
                item(UUID.randomUUID(), true, oldPoint), item(UUID.randomUUID(), true, oldPoint),
                item(UUID.randomUUID(), false, oldPoint)));
        apply.execute(finalResult);
        apply.execute(finalResult);
        assertEquals(75.0, firstPercent());
        assertEquals(75.0, jdbc.queryForObject("SELECT percent FROM topic_test_assignments WHERE consumed_attempt_id=?", Double.class, attempt));
        assertEquals(TopicStatus.PASSED, curricula.find(user).status(topic));
        assertEquals(0, count("SELECT count(*) FROM topic_test_assignments WHERE user_id=? AND awaiting_examiner", user));
        assertEquals(4, count("SELECT count(*) FROM kp_evidence WHERE user_id=? AND attempt_id=?", user, attempt));
        assertEquals(4, count("SELECT count(*) FROM question_attempt_events WHERE user_id=? AND attempt_id=?", user, attempt));
        assertEquals(badges, count("SELECT count(*) FROM learner_badges WHERE user_id=?", user));
        assertEquals(75.0, history.findCourse(user, 20, 0).getFirst().percent());
    }

    @Test void essayOnlyPartialOpensNextTopicWithoutReviewsEvidenceOrContentCalls() {
        apply.execute(topicResult(UUID.randomUUID(), 1, true, List.of()));
        assertEquals(TopicStatus.COMPLETED, curricula.find(user).status(topic));
        assertEquals(TopicStatus.IN_PROGRESS, curricula.find(user).status(nextTopic));
        assertEquals(0, count("SELECT count(*) FROM review_items WHERE user_id=?", user));
        assertEquals(0, count("SELECT count(*) FROM kp_evidence WHERE user_id=?", user));
        assertEquals(0, flags("MID_COURSE"));
        assertNull(history.findCourse(user, 20, 0).getFirst().percent());
        verifyNoInteractions(content);
    }

    @Test void completedReviewIsNotRecreatedButNewFailedEssayGetsItsOwnReviewAndFinalFlag() {
        UUID attempt = UUID.randomUUID(), oldQuestion = UUID.randomUUID(), essayQuestion = UUID.randomUUID();
        jdbc.update("INSERT INTO essay_grading_jobs(event_id,attempt_id,user_id,payload,status) VALUES (?,?,?,?::jsonb,'FAILED')",
                UUID.randomUUID(), attempt, user,
                "{\"data\":{\"items\":[{\"question_version_id\":\"" + essayQuestion + "\"}]}}");
        apply.execute(topicResult(attempt, 1, true, List.of(item(oldQuestion, false, oldPoint))));
        assertEquals(0, flags("MID_COURSE"));
        assertEquals(1, count("SELECT count(*) FROM review_items WHERE user_id=? AND knowledge_point_id=?", user, oldPoint));
        jdbc.update("UPDATE review_items SET status='DONE' WHERE user_id=?", user);
        var finalResult = topicResult(attempt, 2, false,
                List.of(item(oldQuestion, false, oldPoint), item(essayQuestion, false, essayPoint)));
        apply.execute(finalResult);
        apply.execute(finalResult);
        assertEquals(1, count("SELECT count(*) FROM review_items WHERE user_id=? AND knowledge_point_id=?", user, oldPoint));
        assertEquals(1, count("SELECT count(*) FROM review_items WHERE user_id=? AND knowledge_point_id=? AND status='PENDING'", user, essayPoint));
        assertEquals(1, flags("MID_COURSE"));
        assertEquals(1, count("SELECT count(*) FROM remediation_flags f JOIN review_items r ON r.id=ANY(f.review_ids) WHERE f.user_id=? AND r.knowledge_point_id=?", user, essayPoint));
        assertEquals(2, count("SELECT count(*) FROM kp_evidence WHERE user_id=?", user));
        verifyNoInteractions(content);
    }

    @Test void finalScoreOfARetakeNeverReplacesTheFirstTopicScore() {
        apply.execute(topicResult(UUID.randomUUID(), 1, false, List.of(item(UUID.randomUUID(), false, oldPoint))));
        assignTopic();
        UUID retake = UUID.randomUUID();
        apply.execute(topicResult(retake, 1, true, List.of()));
        apply.execute(topicResult(retake, 2, false, List.of(item(UUID.randomUUID(), true, oldPoint))));
        assertEquals(0.0, firstPercent());
        assertEquals(100.0, jdbc.queryForObject("SELECT percent FROM topic_test_assignments WHERE consumed_attempt_id=?", Double.class, retake));
        assertEquals(TopicStatus.PASSED, curricula.find(user).status(topic));
        assertEquals(1, flags("MID_COURSE"));
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void courseDecisionWaitsForTheFirstTopicThenUsesTheFinalAttemptsWrongPoints(boolean finalPassed) {
        UUID attempt = UUID.randomUUID();
        apply.execute(topicResult(attempt, 1, true, List.of()));
        completeCourse(finalPassed);
        assertEquals(0, count("SELECT count(*) FROM course_outcomes WHERE user_id=?", user));
        assertEquals(0, flags("POST_COURSE"));
        assertTrue(json.valueToTree(courseScore.execute(user, course)).path("awaitingExaminer").asBoolean());
        apply.execute(topicResult(attempt, 2, false, List.of(item(UUID.randomUUID(), true, oldPoint))));
        assertEquals(finalPassed ? "PASSED" : "REMEDIATION", outcome());
        if (!finalPassed) {
            assertEquals(1, count("SELECT count(*) FROM course_outcomes o JOIN review_items r ON r.id=ANY(o.review_ids) WHERE o.user_id=? AND r.knowledge_point_id=?", user, finalPoint));
            assertEquals(1, flags("POST_COURSE"));
        }
    }

    @Test void milestoneFinalResultUpdatesDatabaseAndHidesInterimScoreInBothViews() {
        UUID pkg = UUID.randomUUID(), milestoneVersion = UUID.randomUUID(), attempt = UUID.randomUUID();
        assignMilestone(pkg, milestoneVersion);
        var catalogCourse = new LearningContentClient.Course(course, "C", "Course", new BigDecimal("5.5"), true);
        when(content.getTopicSequence()).thenReturn(List.of(new LearningContentClient.Topic(topic, "T", "Topic", 1,
                null, List.of(), LearningSkill.READING, true, catalogCourse)));
        when(content.getPracticeTestMilestones(course)).thenReturn(List.of(
                new LearningContentClient.PracticeTestMilestone(pkg, milestoneVersion, "P", "Practice", 1)));
        apply.execute(result("OFFICIAL_PRACTICE", milestoneVersion, attempt, 1, true,
                List.of(item(UUID.randomUUID(), true, oldPoint))));
        assertNull(practiceTests.execute(user, course).getFirst().percent());
        assertTrue(json.valueToTree(practiceTests.execute(user, course).getFirst()).path("awaitingExaminer").asBoolean());
        assertNull(history.findCourse(user, 20, 0).getFirst().percent());
        assertTrue(json.valueToTree(history.findCourse(user, 20, 0).getFirst()).path("awaitingExaminer").asBoolean());
        var finalResult = result("OFFICIAL_PRACTICE", milestoneVersion, attempt, 2, false,
                List.of(item(UUID.randomUUID(), true, oldPoint), item(UUID.randomUUID(), false, oldPoint)));
        apply.execute(finalResult);
        apply.execute(finalResult);
        assertEquals(50.0, jdbc.queryForObject("SELECT percent FROM practice_test_assignments WHERE consumed_attempt_id=?", Double.class, attempt));
        assertEquals(0, count("SELECT count(*) FROM practice_test_assignments WHERE user_id=? AND awaiting_examiner", user));
        assertEquals(0, count("SELECT count(*) FROM review_items WHERE user_id=?", user));
    }

    @Test void theCourseTestDecidesTheCourseAndAMilestoneScoreCannotUpgradeRemediation() {
        onlyMilestoneCounts();
        completeCourse(false);
        assertEquals("REMEDIATION", outcome());
        UUID milestoneVersion = UUID.randomUUID(), attempt = UUID.randomUUID();
        assignMilestone(UUID.randomUUID(), milestoneVersion);
        apply.execute(result("OFFICIAL_PRACTICE", milestoneVersion, attempt, 1, true, List.of()));
        assertEquals("REMEDIATION", outcome());
        // A full milestone score lifts the weighted total to 1.0, but the failed course test still decides.
        apply.execute(result("OFFICIAL_PRACTICE", milestoneVersion, attempt, 2, false,
                List.of(item(UUID.randomUUID(), true, oldPoint))));
        assertEquals("REMEDIATION", outcome());
    }

    @Test void aPendingMilestonePreventsANewDecisionAndNeverDowngradesAPassedCourse() {
        onlyMilestoneCounts();
        UUID milestoneVersion = UUID.randomUUID(), attempt = UUID.randomUUID();
        assignMilestone(UUID.randomUUID(), milestoneVersion);
        apply.execute(result("OFFICIAL_PRACTICE", milestoneVersion, attempt, 1, true, List.of()));
        completeCourse(true);
        assertNull(outcome());
        apply.execute(result("OFFICIAL_PRACTICE", milestoneVersion, attempt, 2, false,
                List.of(item(UUID.randomUUID(), true, oldPoint))));
        assertEquals("PASSED", outcome());
        UUID laterVersion = UUID.randomUUID(), laterAttempt = UUID.randomUUID();
        assignMilestone(UUID.randomUUID(), laterVersion);
        jdbc.update("UPDATE course_milestone_counts SET milestone_count=2 WHERE course_id=?", course);
        apply.execute(result("OFFICIAL_PRACTICE", laterVersion, laterAttempt, 1, true, List.of()));
        apply.execute(result("OFFICIAL_PRACTICE", laterVersion, laterAttempt, 2, false,
                List.of(item(UUID.randomUUID(), false, oldPoint))));
        assertEquals("PASSED", outcome());
        assertEquals(1.0, jdbc.queryForObject("SELECT total FROM course_outcomes WHERE user_id=?", Double.class, user));
    }

    @Test void finalVersionArrivingFirstMakesTheOlderPartialANoOp() {
        UUID attempt = UUID.randomUUID();
        apply.execute(topicResult(attempt, 2, false, List.of(item(UUID.randomUUID(), true, oldPoint))));
        apply.execute(topicResult(attempt, 1, true, List.of()));
        assertEquals(100.0, firstPercent());
        assertEquals(TopicStatus.PASSED, curricula.find(user).status(topic));
        assertEquals(0, count("SELECT count(*) FROM topic_test_assignments WHERE user_id=? AND awaiting_examiner", user));
    }

    @Test void delayedPlacementKeepsANewerAttemptAndUpdatesOnlyTheLatestOne() {
        UUID older = UUID.randomUUID(), latest = UUID.randomUUID();
        placement(older, 1, "5.0", completed);
        placement(latest, 1, "6.0", completed.plusSeconds(60));
        placement(older, 2, "8.0", completed);
        assertEquals(6.0, jdbc.queryForObject("SELECT band FROM learner_placements WHERE user_id=?", Double.class, user));
        placement(latest, 2, "6.5", completed.plusSeconds(60));
        assertEquals(6.5, jdbc.queryForObject("SELECT band FROM learner_placements WHERE user_id=?", Double.class, user));
    }

    private void assignTopic() {
        jdbc.update("INSERT INTO topic_test_assignments(id,user_id,topic_id,package_id,package_version_id,assigned_at) VALUES (?,?,?,?,?,?)",
                UUID.randomUUID(), user, topic, UUID.randomUUID(), version, Timestamp.from(completed.minusSeconds(600)));
    }
    private void assignMilestone(UUID pkg, UUID milestoneVersion) {
        jdbc.update("INSERT INTO practice_test_assignments(id,user_id,course_id,package_id,package_version_id,assigned_at) VALUES (?,?,?,?,?,?)",
                UUID.randomUUID(), user, course, pkg, milestoneVersion, Timestamp.from(completed.minusSeconds(600)));
    }
    private void onlyMilestoneCounts() {
        jdbc.update("UPDATE course_milestone_counts SET milestone_count=1 WHERE course_id=?", course);
        jdbc.update("INSERT INTO course_score_configs(id,course_id,process_weight,mid_weight,final_weight,practice_share,practice_test_share,pass_threshold,mid_remediation_below) VALUES (?,?,1,0,0,0,1,0.7,0.6)", UUID.randomUUID(), course);
    }
    private void completeCourse(boolean correct) {
        UUID finalVersion = UUID.randomUUID();
        jdbc.update("INSERT INTO course_test_assignments(id,user_id,course_id,package_id,package_version_id,assigned_at) VALUES (?,?,?,?,?,?)",
                UUID.randomUUID(), user, course, UUID.randomUUID(), finalVersion, Timestamp.from(completed.minusSeconds(600)));
        apply.execute(result("COURSE_GATE", finalVersion, UUID.randomUUID(), 1, false,
                List.of(item(UUID.randomUUID(), correct, finalPoint))));
    }
    private AssessmentResult topicResult(UUID attempt, int revision, boolean partial, List<ItemResult> items) {
        return result("TOPIC_GATE", version, attempt, revision, partial, items);
    }
    private AssessmentResult result(String type, UUID packageVersion, UUID attempt, int revision, boolean partial, List<ItemResult> items) {
        return new AssessmentResult(UUID.randomUUID(), user, packageVersion, attempt, UUID.randomUUID(), revision,
                type, completed, items, null, partial);
    }
    private ItemResult item(UUID question, boolean correct, UUID point) {
        return new ItemResult(UUID.randomUUID(), question, correct, correct ? BigDecimal.ONE : BigDecimal.ZERO,
                BigDecimal.ONE, List.of(new KnowledgePointJudgment(point, null)));
    }
    private void placement(UUID attempt, int revision, String band, Instant at) {
        apply.execute(new AssessmentResult(UUID.randomUUID(), user, null, attempt, UUID.randomUUID(), revision,
                "PLACEMENT", at, List.of(), new BigDecimal(band), false));
    }
    private int count(String sql, Object... args) { return jdbc.queryForObject(sql, Integer.class, args); }
    private int flags(String kind) { return count("SELECT count(*) FROM remediation_flags WHERE user_id=? AND kind=?", user, kind); }
    private Double firstPercent() { return jdbc.queryForObject("SELECT first_test_percent FROM topic_progress WHERE user_id=? AND topic_id=?", Double.class, user, topic); }
    private String outcome() { return jdbc.query("SELECT status FROM course_outcomes WHERE user_id=?", (r, i) -> r.getString(1), user).stream().findFirst().orElse(null); }
}
