package com.ieltspath.learning.infrastructure.client;

import com.ieltspath.commonsecurity.header.SecurityHeaders;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.domain.assessment.vo.PlacementPool;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class RestLearningContentClientTest {

    @Test
    void requestsEveryPlacementPackageInOneCallAndMapsThePoolField() {
        server.expect(requestTo(INTERNAL_PATH + "/placement-packages?pool=ALL"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"packageId\":\"" + PACKAGE_ID + "\",\"packageVersionId\":\""
                        + VERSION_ID + "\",\"code\":\"P35\",\"pool\":\"BAND_3_5\"}]", MediaType.APPLICATION_JSON));

        var result = client.getPlacementPackages();

        assertEquals(1, result.size());
        assertEquals(PlacementPool.BAND_3_5, result.getFirst().pool());
        assertEquals(VERSION_ID, result.getFirst().packageVersionId());
    }

    @Test
    void readsPracticeTestMilestonesWithVerifiedBearerAndCorrelation() {
        UUID course=UUID.randomUUID();
        requestWithCorrelation("practice-test-milestone");
        server.expect(requestTo(INTERNAL_PATH+"/courses/"+course+"/practice-test-milestones"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION,"Bearer test-internal-token"))
                .andExpect(header(SecurityHeaders.CORRELATION_ID,"practice-test-milestone"))
                .andRespond(withSuccess("[{\"packageId\":\""+PACKAGE_ID+"\",\"packageVersionId\":\""+VERSION_ID
                        +"\",\"code\":\"PT\",\"title\":\"Checkpoint\",\"afterTopicSequence\":2}]",MediaType.APPLICATION_JSON));
        var result=client.getPracticeTestMilestones(course);
        assertEquals(1,result.size());
        assertEquals(VERSION_ID,result.getFirst().packageVersionId());
        assertEquals(2,result.getFirst().afterTopicSequence());
    }

    @Test
    void readsLessonAccessSummaryBeforeRequestingLessonMedia() {
        server.expect(requestTo(INTERNAL_PATH + "/lessons/" + LESSON_ID + "/access"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"lessonId":"%s","topicId":"%s","code":"L4","title":"Lesson",
                         "sortOrder":4,"knowledgePointIds":[],"exerciseBlockIds":[],
                         "skills":["LISTENING"],"courseId":"%s","skill":"LISTENING","skillPosition":4}
                        """.formatted(LESSON_ID, TOPIC_ID, UUID.randomUUID()), MediaType.APPLICATION_JSON));
        var summary = client.getLessonAccessSummary(LESSON_ID);
        assertEquals(4, summary.sortOrder());
        assertEquals(4, summary.skillPosition());
    }

    @Test
    void requestsSignedAudioOnlyForTheLessonPayloadFetch() {
        server.expect(requestTo(INTERNAL_PATH + "/lessons/" + LESSON_ID + "?signedAudio=true"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"lessonId":"%s","topicId":"%s","code":"L4","title":"Lesson",
                         "sortOrder":4,"knowledgePointIds":[],"blocks":[],"skills":["LISTENING"]}
                        """.formatted(LESSON_ID, TOPIC_ID), MediaType.APPLICATION_JSON));
        assertEquals(LESSON_ID, client.getLesson(LESSON_ID, true).lessonId());
    }

    @Test
    void readsActiveRubricAndTheErrorTypeCatalog() {
        server.expect(requestTo(INTERNAL_PATH + "/rubrics/active?task=TASK_2"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"code":"IELTS_WRITING","task":"TASK_2","version":2,"sourceNote":"Public descriptors",
                         "criteria":[{"code":"TR","name":"Task Response","description":"Evaluate the response",
                           "sortOrder":1,"bandDescriptors":[{"band":6.0,"descriptor":"Addresses the task."}],
                           "subKnowledgePoints":[{"id":"20000000-0000-4000-8000-000000000003",
                             "code":"TOPIC_SENTENCE","name":"Topic sentence","description":"Clear opening"}]}],
                         "examples":[{"band":6.0,"prompt":"Question","essay":"Original essay","commentary":"Reason"}]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(INTERNAL_PATH + "/error-types"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"code":"GRAMMAR","name":"Grammar","category":"GRAMMAR","severity":1,"fixHint":"Check tense.",
                          "knowledgePointId":"20000000-0000-4000-8000-000000000003","skills":["READING","LISTENING"]}]
                        """, MediaType.APPLICATION_JSON));

        var rubric = client.getActiveRubric("TASK_2");
        var errors = client.activeErrorTypes();

        assertEquals("IELTS_WRITING", rubric.code());
        assertEquals(2, rubric.version());
        assertEquals(new BigDecimal("6.0"), rubric.criteria().getFirst().bandDescriptors().getFirst().band());
        assertEquals("TOPIC_SENTENCE", rubric.criteria().getFirst().subKnowledgePoints().getFirst().code());
        assertEquals("GRAMMAR", errors.getFirst().code());
        assertEquals(UUID.fromString("20000000-0000-4000-8000-000000000003"), errors.getFirst().knowledgePointId());
        assertEquals(java.util.List.of("READING", "LISTENING"), errors.getFirst().skills());
    }

    @Test
    void oldRubricJsonWithoutSubKnowledgePointsReadsAsEmpty() {
        server.expect(requestTo(INTERNAL_PATH + "/rubrics/active?task=TASK_2"))
                .andRespond(withSuccess("""
                        {"code":"IELTS_WRITING","task":"TASK_2","version":1,"sourceNote":"source",
                         "criteria":[{"code":"CC","name":"CC","description":"","sortOrder":1}],"examples":[]}
                        """, MediaType.APPLICATION_JSON));
        assertEquals(List.of(), client.getActiveRubric("TASK_2").criteria().getFirst().subKnowledgePoints());
    }

    @Test
    void progressMetadataUsesOneBatchAndForwardsAuthentication() {
        UUID course = UUID.randomUUID();
        server.expect(requestTo(INTERNAL_PATH + "/progress-metadata"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-internal-token"))
                .andExpect(content().json("{\"courseIds\":[\"" + course + "\"]}"))
                .andRespond(withSuccess("{\"revision\":\"v1\",\"complete\":true,\"lessons\":[]}", MediaType.APPLICATION_JSON));
        var result = client.progressMetadata(List.of(course));
        assertTrue(result.complete());
        assertEquals("v1", result.revision());
    }
    private static final String BASE_URL = "http://content.test";

    private static final String INTERNAL_PATH = BASE_URL + "/internal/learning-content";
    private static final UUID TOPIC_ID = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID KP_ID = UUID.fromString("20000000-0000-4000-8000-000000000003");
    private static final UUID LESSON_ID = UUID.fromString("20000000-0000-4000-8000-000000000101");
    private static final UUID PACKAGE_ID = UUID.fromString("20000000-0000-4000-8000-000000000301");
    private static final UUID VERSION_ID = UUID.fromString("20000000-0000-4000-8000-000000000401");
    private MockRestServiceServer server;
    private RestLearningContentClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new RestLearningContentClient(builder.build());
        var jwt = Jwt.withTokenValue("test-internal-token").header("alg", "HS256")
                .subject(UUID.randomUUID().toString()).issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60)).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, List.of()));
    }

    @AfterEach
    void cleanUp() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
        server.verify();
    }

    @Test
    void forwardsVerifiedJwtAndCorrelationAndMapsTopicSequence() {
        MockHttpServletRequest request = requestWithCorrelation("learning-request-123");
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer unverified-request-header");
        request.addHeader("X-User-Id", UUID.randomUUID().toString());
        server.expect(requestTo(INTERNAL_PATH + "/topic-sequence"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-internal-token"))
                .andExpect(header(SecurityHeaders.CORRELATION_ID, "learning-request-123"))
                .andExpect(headerDoesNotExist("X-User-Id"))
                .andRespond(withSuccess("""
                        [{"topicId":"10000000-0000-4000-8000-000000000001",
                          "code":"DEMO_READING","name":"Demo IELTS Reading","sortOrder":900,
                          "requiredFeatureKey":"PREMIUM_CONTENT",
                          "knowledgePoints":[{"id":"20000000-0000-4000-8000-000000000003",
                            "code":"DR_TOPIC_SENTENCE","name":"Topic sentence","learningType":"PROCEDURE",
                            "skill":"READING","description":null,"hasPracticeSet":true}]}]
                        """, MediaType.APPLICATION_JSON));

        var topics = client.getTopicSequence();

        assertEquals(1, topics.size());
        var topic = topics.getFirst();
        assertEquals(TOPIC_ID, topic.topicId());
        assertEquals("DEMO_READING", topic.code());
        assertEquals(900, topic.sortOrder());
        assertEquals("PREMIUM_CONTENT", topic.requiredFeatureKey());
        assertNull(topic.course());
        var knowledgePoint = topic.knowledgePoints().getFirst();
        assertEquals(KP_ID, knowledgePoint.id());
        assertEquals("PROCEDURE", knowledgePoint.learningType());
        assertEquals("READING", knowledgePoint.skill());
        assertNull(knowledgePoint.description());
        assertTrue(knowledgePoint.hasPracticeSet());
    }

    @Test
    void mapsTopicCourseMetadataInSequence() {
        server.expect(requestTo(INTERNAL_PATH + "/topic-sequence"))
                .andRespond(withSuccess("""
                        [{"topicId":"10000000-0000-4000-8000-000000000001","code":"R65",
                          "name":"Reading 6.5","sortOrder":960,"requiredFeatureKey":null,
                          "skill":"READING","hasTopicTest":true,
                          "course":{"courseId":"30000000-0000-4000-8000-000000000002",
                            "code":"IELTS_6_5","name":"IELTS 6.5","bandLevel":6.5,"hasCourseTest":true},
                          "knowledgePoints":[]}]
                        """, MediaType.APPLICATION_JSON));

        var course = client.getTopicSequence().getFirst().course();

        assertEquals(UUID.fromString("30000000-0000-4000-8000-000000000002"), course.courseId());
        assertEquals("IELTS_6_5", course.code());
        assertEquals("IELTS 6.5", course.name());
        assertEquals(new BigDecimal("6.5"), course.bandLevel());
        assertTrue(course.hasCourseTest());
    }

    @Test
    void mapsOptionalCourseAndTopicDescriptionsAndCoverImageUrl() {
        server.expect(requestTo(INTERNAL_PATH + "/topic-sequence"))
                .andRespond(withSuccess("""
                        [{"topicId":"10000000-0000-4000-8000-000000000001","code":"R65",
                          "name":"Reading 6.5","description":"Build inference skills","sortOrder":960,
                          "requiredFeatureKey":null,"skill":"READING","hasTopicTest":true,
                          "course":{"courseId":"30000000-0000-4000-8000-000000000002",
                            "code":"IELTS_6_5","name":"IELTS 6.5","bandLevel":6.5,"hasCourseTest":true,
                            "coverImageUrl":"https://cdn.example/course.jpg","description":"Course overview"},
                          "knowledgePoints":[]}]
                        """, MediaType.APPLICATION_JSON));

        var topic = client.getTopicSequence().getFirst();

        assertEquals("Build inference skills", topic.description());
        assertEquals("https://cdn.example/course.jpg", topic.course().coverImageUrl());
        assertEquals("Course overview", topic.course().description());
    }

    @Test
    void olderTopicSequencePayloadKeepsNewFieldsNull() {
        server.expect(requestTo(INTERNAL_PATH + "/topic-sequence"))
                .andRespond(withSuccess("""
                        [{"topicId":"10000000-0000-4000-8000-000000000001","code":"R65",
                          "name":"Reading 6.5","sortOrder":960,"requiredFeatureKey":null,
                          "skill":"READING","hasTopicTest":true,
                          "course":{"courseId":"30000000-0000-4000-8000-000000000002",
                            "code":"IELTS_6_5","name":"IELTS 6.5","bandLevel":6.5,"hasCourseTest":true},
                          "knowledgePoints":[]}]
                        """, MediaType.APPLICATION_JSON));

        var topic = client.getTopicSequence().getFirst();

        assertNull(topic.description());
        assertNull(topic.course().coverImageUrl());
        assertNull(topic.course().description());
    }

    @Test
    void mapsDerivedSkillsAndFallsBackToTheSingleSkillOfAnOlderResponse() {
        server.expect(requestTo(INTERNAL_PATH + "/topic-sequence"))
                .andRespond(withSuccess("""
                        [{"topicId":"10000000-0000-4000-8000-000000000001","code":"MIX","name":"Mixed",
                          "sortOrder":955,"requiredFeatureKey":null,"skill":null,"hasTopicTest":true,
                          "skills":["READING","LISTENING","WRITING"],"knowledgePoints":[]},
                         {"topicId":"10000000-0000-4000-8000-000000000002","code":"OLD","name":"Older",
                          "sortOrder":900,"requiredFeatureKey":null,"skill":"READING","hasTopicTest":true,
                          "knowledgePoints":[]}]
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(INTERNAL_PATH + "/lessons/" + LESSON_ID))
                .andRespond(withSuccess("""
                        {"lessonId":"20000000-0000-4000-8000-000000000101",
                         "topicId":"10000000-0000-4000-8000-000000000001","code":"T1","title":"Trees",
                         "summary":null,"sortOrder":1,"knowledgePointIds":[],"blocks":[],
                         "skill":null,"skills":["LISTENING","READING"]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(INTERNAL_PATH + "/topics/" + TOPIC_ID + "/lessons"))
                .andRespond(withSuccess("""
                        [{"lessonId":"20000000-0000-4000-8000-000000000101",
                          "topicId":"10000000-0000-4000-8000-000000000001","code":"T1","title":"Trees",
                          "summary":null,"sortOrder":1,"knowledgePointIds":[],"exerciseBlockIds":[],
                          "skills":["WRITING","READING"]}]
                        """, MediaType.APPLICATION_JSON));

        var topics = client.getTopicSequence();
        var lesson = client.getLesson(LESSON_ID);
        var summary = client.getTopicLessons(TOPIC_ID).getFirst();

        assertEquals(List.of(LearningSkill.LISTENING, LearningSkill.READING, LearningSkill.WRITING),
                List.copyOf(topics.getFirst().skills()));
        assertEquals(Set.of(LearningSkill.READING), topics.get(1).skills());
        assertEquals(Set.of(LearningSkill.LISTENING, LearningSkill.READING), lesson.skills());
        assertEquals(Set.of(LearningSkill.READING, LearningSkill.WRITING), summary.skills());
    }

    @Test
    void mapsCourseTestPackages() {
        UUID courseId = UUID.fromString("30000000-0000-4000-8000-000000000002");
        server.expect(requestTo(INTERNAL_PATH + "/courses/" + courseId + "/test-packages"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"packageId":"28000000-0000-4000-8000-080000000005",
                          "packageVersionId":"28000000-0000-4000-8000-090000000005",
                          "code":"COURSE-6_5-READING"}]
                        """, MediaType.APPLICATION_JSON));

        var testPackage = client.getCourseTestPackages(courseId).getFirst();

        assertEquals(UUID.fromString("28000000-0000-4000-8000-080000000005"), testPackage.packageId());
        assertEquals(UUID.fromString("28000000-0000-4000-8000-090000000005"), testPackage.packageVersionId());
        assertEquals("COURSE-6_5-READING", testPackage.code());
    }

    @Test
    void mapsLessonSummaryIdentifiers() {
        server.expect(requestTo(INTERNAL_PATH + "/topics/" + TOPIC_ID + "/lessons"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"lessonId":"20000000-0000-4000-8000-000000000101",
                          "topicId":"10000000-0000-4000-8000-000000000001","code":"L1",
                          "title":"Topic sentences","summary":null,"sortOrder":1,
                          "knowledgePointIds":["20000000-0000-4000-8000-000000000003"],
                          "exerciseBlockIds":["20000000-0000-4000-8000-000000000202"]}]
                        """, MediaType.APPLICATION_JSON));

        var lesson = client.getTopicLessons(TOPIC_ID).getFirst();

        assertEquals(LESSON_ID, lesson.lessonId());
        assertEquals(TOPIC_ID, lesson.topicId());
        assertEquals("L1", lesson.code());
        assertEquals(List.of(KP_ID), lesson.knowledgePointIds());
        assertEquals(List.of(UUID.fromString("20000000-0000-4000-8000-000000000202")),
                lesson.exerciseBlockIds());
    }

    @Test
    void mapsLessonBlocksAndChoiceAndFillAnswerSpecs() {
        server.expect(requestTo(INTERNAL_PATH + "/lessons/" + LESSON_ID))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"lessonId":"20000000-0000-4000-8000-000000000101",
                         "topicId":"10000000-0000-4000-8000-000000000001","code":"L1",
                         "title":"Topic sentences","summary":null,"sortOrder":1,
                         "knowledgePointIds":["20000000-0000-4000-8000-000000000003"],
                         "blocks":[
                           {"blockId":"20000000-0000-4000-8000-000000000201","blockType":"TEXT",
                            "sortOrder":1,"textContent":"Lesson prose"},
                           {"blockId":"20000000-0000-4000-8000-000000000204","blockType":"ASSET",
                            "sortOrder":2,"asset":{"id":"20000000-0000-4000-8000-000000000801",
                              "assetType":"PASSAGE","textContent":"A reading passage.",
                              "mediaReference":null,"durationSeconds":null}},
                           {"blockId":"20000000-0000-4000-8000-000000000207","blockType":"VOCABULARY",
                            "sortOrder":3,"vocabularySenseIds":["20000000-0000-4000-8000-000000000901"]},
                           {"blockId":"20000000-0000-4000-8000-000000000202","blockType":"EXERCISE",
                            "sortOrder":4,"questions":[
                              {"questionVersionId":"20000000-0000-4000-8000-000000000013",
                               "sortOrder":1,"stem":"Which sentence is the topic sentence?",
                               "options":[{"optionKey":"A","content":"Main idea","sortOrder":1}],
                               "answerSpec":{"type":"CHOICE","correct":"A"},
                               "explanation":"A states the main idea.","hint":"Compare the scope of the options.",
                               "knowledgePointIds":["20000000-0000-4000-8000-000000000003"]},
                              {"questionVersionId":"20000000-0000-4000-8000-000000000012",
                               "sortOrder":2,"stem":"People who doubt are called ____.","options":null,
                               "answerSpec":{"type":"FILL","accepted":["critics"]},
                               "explanation":"The passage says critics.","hint":"Find the noun near the contrast.",
                               "knowledgePointIds":["20000000-0000-4000-8000-000000000003"]}]}]}
                        """, MediaType.APPLICATION_JSON));

        var lesson = client.getLesson(LESSON_ID);

        assertEquals(LESSON_ID, lesson.lessonId());
        assertEquals(4, lesson.blocks().size());
        assertEquals("Lesson prose", lesson.blocks().get(0).textContent());
        var passage = lesson.blocks().get(1).asset();
        assertEquals(UUID.fromString("20000000-0000-4000-8000-000000000801"), passage.id());
        assertEquals("PASSAGE", passage.assetType());
        assertEquals("A reading passage.", passage.textContent());
        assertNull(passage.mediaReference());
        assertNull(passage.durationSeconds());
        assertEquals(List.of(UUID.fromString("20000000-0000-4000-8000-000000000901")),
                lesson.blocks().get(2).vocabularySenseIds());
        var questions = lesson.blocks().get(3).questions();
        assertEquals(2, questions.size());
        assertEquals("A", questions.getFirst().options().getFirst().optionKey());
        assertEquals("Main idea", questions.getFirst().options().getFirst().content());
        assertEquals("A", questions.getFirst().answerSpec().get("correct"));
        assertEquals("A states the main idea.", questions.getFirst().explanation());
        assertEquals("Compare the scope of the options.", questions.getFirst().hint());
        assertEquals("Find the noun near the contrast.", questions.get(1).hint());
        assertEquals(List.of(KP_ID), questions.getFirst().knowledgePointIds());
        assertNull(questions.get(1).options());
        assertEquals("FILL", questions.get(1).answerSpec().get("type"));
        assertEquals(List.of("critics"), questions.get(1).answerSpec().get("accepted"));
    }

    @Test
    void mapsTopicTestPackages() {
        server.expect(requestTo(INTERNAL_PATH + "/topics/" + TOPIC_ID + "/test-packages"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"packageId":"20000000-0000-4000-8000-000000000301",
                          "packageVersionId":"20000000-0000-4000-8000-000000000401","code":"X1"}]
                        """, MediaType.APPLICATION_JSON));

        var testPackage = client.getTopicTestPackages(TOPIC_ID).getFirst();

        assertEquals(PACKAGE_ID, testPackage.packageId());
        assertEquals(VERSION_ID, testPackage.packageVersionId());
        assertEquals("X1", testPackage.code());
    }

    @Test
    void sendsPracticeSearchAndMapsEligiblePackages() {
        requestWithCorrelation("practice-search-123");
        server.expect(requestTo(INTERNAL_PATH + "/practice-sets/search"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-internal-token"))
                .andExpect(header(SecurityHeaders.CORRELATION_ID, "practice-search-123"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"knowledgePointId":"20000000-0000-4000-8000-000000000003",
                         "excludePackageIds":["20000000-0000-4000-8000-000000000301"],
                         "minQuestions":3,"limit":2}
                        """))
                .andRespond(withSuccess("""
                        [{"packageId":"20000000-0000-4000-8000-000000000501",
                          "packageVersionId":"20000000-0000-4000-8000-000000000601",
                          "code":"PS-KP1-A","questionCount":4,"matchedQuestionCount":3}]
                        """, MediaType.APPLICATION_JSON));

        var practiceSet = client.searchPracticeSets(KP_ID, List.of(PACKAGE_ID), 3, 2).getFirst();

        assertEquals(UUID.fromString("20000000-0000-4000-8000-000000000501"), practiceSet.packageId());
        assertEquals(UUID.fromString("20000000-0000-4000-8000-000000000601"), practiceSet.packageVersionId());
        assertEquals("PS-KP1-A", practiceSet.code());
        assertEquals(4, practiceSet.questionCount());
        assertEquals(3, practiceSet.matchedQuestionCount());
    }

    @Test
    void asksForShortWritingSetsAndKeepsOnlyTheOneQuestionPrompts() {
        requestWithCorrelation("short-writing-search");
        server.expect(requestTo(INTERNAL_PATH + "/practice-sets/search"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"knowledgePointId":"20000000-0000-4000-8000-000000000003",
                         "excludePackageIds":["20000000-0000-4000-8000-000000000301"],
                         "minQuestions":1,"limit":5,"shortWritingOnly":true}
                        """))
                .andRespond(withSuccess("""
                        [{"packageId":"20000000-0000-4000-8000-000000000501",
                          "packageVersionId":"20000000-0000-4000-8000-000000000601",
                          "code":"PS-KP1-A","questionCount":4,"matchedQuestionCount":3},
                         {"packageId":"20000000-0000-4000-8000-000000000502",
                          "packageVersionId":"20000000-0000-4000-8000-000000000602",
                          "code":"PS-WR-AGR-1","questionCount":1,"matchedQuestionCount":1}]
                        """, MediaType.APPLICATION_JSON));

        var sets = client.searchShortWritingSets(KP_ID, List.of(PACKAGE_ID), 5);

        assertEquals(List.of("PS-WR-AGR-1"), sets.stream().map(set -> set.code()).toList());
    }

    @Test
    void countsShortWritingSetsWithOneQuestionAndTheShortFlag() {
        requestWithCorrelation("short-writing-availability");
        server.expect(requestTo(INTERNAL_PATH + "/practice-sets/availability"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"knowledgePointIds":["20000000-0000-4000-8000-000000000003"],
                         "excludePackageIds":[],"minQuestions":1,"shortWritingOnly":true}
                        """))
                .andRespond(withSuccess("""
                        {"counts":{"20000000-0000-4000-8000-000000000003":2}}
                        """, MediaType.APPLICATION_JSON));

        var counts = client.shortWritingAvailability(List.of(KP_ID), List.of());

        assertEquals(2, counts.get(KP_ID));
    }

    @Test
    void mapsPackageSectionsScoresAndKnowledgePointMappings() {
        server.expect(requestTo(INTERNAL_PATH + "/package-versions/" + VERSION_ID))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"packageVersionId":"20000000-0000-4000-8000-000000000401",
                         "packageId":"20000000-0000-4000-8000-000000000301","packageType":"TOPIC_TEST",
                         "topicId":"10000000-0000-4000-8000-000000000001","rules":{},
                         "sections":[{"sectionId":"20000000-0000-4000-8000-000000000701",
                           "title":"Street trees","skill":"READING","instructions":null,"sortOrder":1,
                           "passage":"City trees improve life.",
                           "items":[{"questionVersionId":"20000000-0000-4000-8000-000000000002",
                             "sortOrder":1,"stem":"What is the passage mainly about?",
                             "options":[{"optionKey":"B","content":"City life","sortOrder":2}],
                             "answerSpec":{"type":"CHOICE","correct":"B"},
                             "explanation":"The passage describes benefits.","hint":"Package hints stay ignored.","maxScore":1.5,
                             "knowledgePointMappings":[{
                               "knowledgePointId":"20000000-0000-4000-8000-000000000003","weight":0.75}]}]}]}
                        """, MediaType.APPLICATION_JSON));

        var version = client.getPackageVersion(VERSION_ID);

        assertEquals(VERSION_ID, version.packageVersionId());
        assertEquals(PACKAGE_ID, version.packageId());
        assertEquals("TOPIC_TEST", version.packageType());
        assertEquals(TOPIC_ID, version.topicId());
        assertTrue(version.rules().isEmpty());
        var section = version.sections().getFirst();
        assertEquals(UUID.fromString("20000000-0000-4000-8000-000000000701"), section.sectionId());
        assertEquals("READING", section.skill());
        assertEquals("City trees improve life.", section.passage());
        assertNull(section.instructions());
        var item = section.items().getFirst();
        assertEquals("B", item.answerSpec().get("correct"));
        assertEquals(new BigDecimal("1.5"), item.maxScore());
        assertEquals(KP_ID, item.knowledgePointMappings().getFirst().knowledgePointId());
        assertEquals(new BigDecimal("0.75"), item.knowledgePointMappings().getFirst().weight());
        assertEquals("Package hints stay ignored.", item.hint());
    }

    @ParameterizedTest
    @MethodSource("invalidCorrelationIds")
    void generatesCorrelationIdForMissingOrInvalidRequestHeader(String correlationId) {
        requestWithCorrelation(correlationId);
        server.expect(requestTo(INTERNAL_PATH + "/topic-sequence"))
                .andExpect(outbound -> assertDoesNotThrow(() -> UUID.fromString(
                        outbound.getHeaders().getFirst(SecurityHeaders.CORRELATION_ID))))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        assertTrue(client.getTopicSequence().isEmpty());
    }

    private static Stream<String> invalidCorrelationIds() {
        return Stream.of(null, "", "   ", "x".repeat(129), "unsafe\ncorrelation");
    }

    @Test
    void generatesCorrelationIdWithoutServletRequestContext() {
        server.expect(requestTo(INTERNAL_PATH + "/topic-sequence"))
                .andExpect(outbound -> assertDoesNotThrow(() -> UUID.fromString(
                        outbound.getHeaders().getFirst(SecurityHeaders.CORRELATION_ID))))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        assertTrue(client.getTopicSequence().isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"404,404,NOT_FOUND", "503,503,CONTENT_UNAVAILABLE", "400,502,CONTENT_FAILURE",
            "401,502,CONTENT_FAILURE", "403,502,CONTENT_FAILURE", "500,502,CONTENT_FAILURE"})
    void translatesHttpErrorsWithoutExposingContentResponse(int contentStatus, int status, String code) {
        server.expect(contentStatus >= 500 ? ExpectedCount.twice() : ExpectedCount.once(),
                        requestTo(INTERNAL_PATH + "/lessons/" + LESSON_ID))
                .andRespond(withStatus(HttpStatus.valueOf(contentStatus))
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"message\":\"private-content-response\"}"));

        var exception = assertThrows(LearningRequestException.class, () -> client.getLesson(LESSON_ID));

        assertEquals(status, exception.getStatus());
        assertEquals(code, exception.getCode());
        assertFalse(exception.getMessage().contains("private-content-response"));
        assertNull(exception.getCause());
    }

    @Test
    void translatesTransportFailureToContentUnavailable() {
        server.expect(ExpectedCount.twice(), requestTo(INTERNAL_PATH + "/topic-sequence"))
                .andRespond(withException(new IOException("private-transport-detail")));

        var exception = assertThrows(LearningRequestException.class, client::getTopicSequence);

        assertEquals(503, exception.getStatus());
        assertEquals("CONTENT_UNAVAILABLE", exception.getCode());
        assertFalse(exception.getMessage().contains("private-transport-detail"));
        assertNull(exception.getCause());
    }

    @Test
    void translatesMalformedResponseToContentFailure() {
        server.expect(requestTo(INTERNAL_PATH + "/lessons/" + LESSON_ID))
                .andRespond(withSuccess("{private-invalid-json", MediaType.APPLICATION_JSON));

        var exception = assertThrows(LearningRequestException.class, () -> client.getLesson(LESSON_ID));

        assertEquals(502, exception.getStatus());
        assertEquals("CONTENT_FAILURE", exception.getCode());
        assertFalse(exception.getMessage().contains("private-invalid-json"));
        assertNull(exception.getCause());
    }

    @Test
    void translatesMissingResponseBodyToContentFailure() {
        server.expect(requestTo(INTERNAL_PATH + "/lessons/" + LESSON_ID))
                .andRespond(withNoContent());

        var exception = assertThrows(LearningRequestException.class, () -> client.getLesson(LESSON_ID));

        assertEquals(502, exception.getStatus());
        assertEquals("CONTENT_FAILURE", exception.getCode());
    }

    @Test
    void anEventConsumerWithNoRequestCallsContentWithTheWorkerToken() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        MockRestServiceServer workerServer = MockRestServiceServer.bindTo(builder).build();
        var workerClient = new RestLearningContentClient(builder.build(), () -> java.util.Optional.of("worker-token"));
        workerServer.expect(requestTo(INTERNAL_PATH + "/topic-sequence"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer worker-token"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        assertEquals(0, workerClient.getTopicSequence().size());
        workerServer.verify();
    }

    @Test
    void aRequestWithoutAVerifiedJwtNeverFallsBackToTheWorkerToken() {
        SecurityContextHolder.clearContext();
        requestWithCorrelation("a-request");
        var workerClient = new RestLearningContentClient(RestClient.builder().baseUrl(BASE_URL).build(),
                () -> java.util.Optional.of("worker-token"));

        var exception = assertThrows(LearningRequestException.class, workerClient::getTopicSequence);

        assertEquals(401, exception.getStatus());
    }

    @Test
    void rejectsRawRequestBearerWithoutVerifiedJwt() {
        SecurityContextHolder.clearContext();
        requestWithCorrelation("raw-request").addHeader(HttpHeaders.AUTHORIZATION, "Bearer raw-request-token");

        var exception = assertThrows(LearningRequestException.class, client::getTopicSequence);

        assertEquals(401, exception.getStatus());
        assertEquals("UNAUTHORIZED", exception.getCode());
    }

    @Test
    void rejectsUnauthenticatedJwt() {
        SecurityContextHolder.getContext().getAuthentication().setAuthenticated(false);

        var exception = assertThrows(LearningRequestException.class, client::getTopicSequence);

        assertEquals(401, exception.getStatus());
        assertEquals("UNAUTHORIZED", exception.getCode());
    }

    private MockHttpServletRequest requestWithCorrelation(String correlationId) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (correlationId != null) request.addHeader(SecurityHeaders.CORRELATION_ID, correlationId);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        return request;
    }
}
