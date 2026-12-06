package com.ieltspath.learning.api.staff.controller;

import com.ieltspath.commonsecurity.config.CommonSecurityAutoConfiguration;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.shared.exception.GlobalExceptionHandler;
import com.ieltspath.learning.api.staff.exception.AiResultReportRequestExceptionHandler;
import com.ieltspath.learning.application.service.AiResultReportFixtures;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.staff.service.AiResultReportSettings;
import com.ieltspath.learning.application.staff.service.AiResultSubjects;
import com.ieltspath.learning.application.staff.service.ReportedResult;
import com.ieltspath.learning.application.staff.usecase.CreateAiResultReportUseCase;
import com.ieltspath.learning.application.staff.usecase.GetAiResultReportUseCase;
import com.ieltspath.learning.application.staff.usecase.ListAiResultReportsUseCase;
import com.ieltspath.learning.domain.staff.aggregate.AiResultReport;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import com.ieltspath.learning.domain.staff.repository.StaffInsightRepository;
import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultReportStatus;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Every refusal of a report, with the real create use case behind the controller: the status, the stable
 * {@code details.code}, the id of an existing report, and a Vietnamese message with diacritics.
 */
@WebMvcTest(controllers = AiResultReportController.class, properties = {"spring.cloud.config.enabled=false",
        "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"})
@Import({CommonSecurityAutoConfiguration.class, GlobalExceptionHandler.class,
        AiResultReportRequestExceptionHandler.class, CreateAiResultReportUseCase.class,
        AiResultReportErrorsWebTest.Settings.class})
class AiResultReportErrorsWebTest {
    static final byte[] KEY = new byte[32];
    static {
        new SecureRandom().nextBytes(KEY);
    }
    /** A Vietnamese sentence carries at least one letter with a diacritic. */
    private static final Pattern VIETNAMESE = Pattern.compile(
            ".*[ạảãàáâấầẩẫậăắằẳẵặẹẻẽèéêếềểễệỉĩịọỏõòóôốồổỗộơớờởỡợụủũùúưứừửữựỳýỷỹỵđ].*", Pattern.CASE_INSENSITIVE);

    @TestConfiguration
    static class Settings {
        @Bean
        AiResultReportSettings settings() {
            return new AiResultReportSettings(5, 30, 72);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(KEY));
    }

    @Autowired MockMvc mvc;
    @MockitoBean CurrentUserProvider currentUser;
    @MockitoBean LearnerLock lock;
    @MockitoBean AiResultSubjects subjects;
    @MockitoBean AiResultReportRepository reports;
    @MockitoBean StaffInsightRepository workItems;
    @MockitoBean com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore outbox;
    @MockitoBean GetAiResultReportUseCase get;
    @MockitoBean ListAiResultReportsUseCase list;

    private final UUID learner = UUID.randomUUID();
    private final UUID subjectId = UUID.randomUUID();

    @BeforeEach
    void identity() {
        when(currentUser.requireUserId()).thenReturn(learner);
        when(reports.insert(any())).thenReturn(true);
    }

    private ResultActions create(String reason, String note) throws Exception {
        return mvc.perform(post("/api/learning/ai-result-reports").with(user("learner").roles("CUSTOMER"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"subjectType\":\"WRITING_SUBMISSION\",\"subjectId\":\""
                        + subjectId + "\",\"reason\":\"" + reason + "\"" + (note == null ? "" : ",\"note\":\"" + note + "\"")
                        + "}"));
    }

    private void result(Instant gradedAt) {
        var essay = AiResultReportFixtures.lessonEssay(learner, AiResultReportFixtures.prompt(UUID.randomUUID(), List.of()),
                AiResultReportFixtures.grade(), 3, UUID.randomUUID()).gradedAt(gradedAt);
        when(subjects.find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId))
                .thenReturn(Optional.of(new ReportedResult.Writing(essay)));
    }

    private ResultActions inVietnamese(ResultActions actions) throws Exception {
        return actions.andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.matchesPattern(VIETNAMESE)));
    }

    @Test
    void aResultNotFoundIsA404WithItsCode() throws Exception {
        when(subjects.find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.empty());

        inVietnamese(create("WRONG_SCORE", null).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.details.code").value("AI_RESULT_NOT_FOUND")));
    }

    @Test
    void aResultNotGradedByTheAiIsA409WithItsCode() throws Exception {
        var essay = AiResultReportFixtures.essayForExaminer(learner, AiResultReportFixtures.prompt(UUID.randomUUID(), List.of()));
        when(subjects.find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId))
                .thenReturn(Optional.of(new ReportedResult.Writing(essay)));

        inVietnamese(create("WRONG_SCORE", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.details.code").value("AI_RESULT_NOT_REPORTABLE")));
    }

    @Test
    void aResultGradedTooLongAgoIsA409WithItsCodeAndTheConfiguredNumberOfDays() throws Exception {
        result(Instant.now().minus(Duration.ofDays(31)));

        inVietnamese(create("WRONG_SCORE", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.details.code").value("AI_RESULT_TOO_OLD"))
                .andExpect(jsonPath("$.message").value("Chỉ báo cáo được kết quả chấm trong 30 ngày gần đây.")));
    }

    @Test
    void aResultAlreadyReportedIsA409WithItsCodeAndTheExistingReportId() throws Exception {
        result(Instant.now().minus(Duration.ofHours(1)));
        UUID existing = UUID.randomUUID();
        when(reports.findBySubject(AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.of(
                AiResultReport.restore(existing, learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId,
                        AiResultReportReason.WRONG_SCORE, null, AiResultReportStatus.PENDING, (AiResultReportFault) null,
                        null, null, null, 3, UUID.randomUUID(), 0, Instant.now(), java.time.Instant.parse("2099-01-01T00:00:00Z"))));

        inVietnamese(create("WRONG_SCORE", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.details.code").value("AI_RESULT_ALREADY_REPORTED"))
                .andExpect(jsonPath("$.details.reportId").value(existing.toString())));
    }

    @Test
    void aLearnerOverTheDailyLimitGetsA429WithItsCodeAndTheConfiguredNumber() throws Exception {
        result(Instant.now().minus(Duration.ofHours(1)));
        when(reports.countSentSince(any(), any())).thenReturn(5L);

        inVietnamese(create("WRONG_SCORE", null).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.details.code").value("AI_RESULT_REPORT_LIMIT"))
                .andExpect(jsonPath("$.message").value("Bạn đã gửi 5 báo cáo trong 24 giờ qua. Hãy thử lại sau.")));
    }

    @Test
    void aReportWithAnInvalidReasonOrNoteIsA400WithAVietnameseMessage() throws Exception {
        inVietnamese(create("OTHER", null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Vui lòng nhập ghi chú khi chọn lý do Khác.")));
        inVietnamese(create("OTHER", "   ").andExpect(status().isBadRequest()));
        inVietnamese(create("WRONG_FEEDBACK", "x".repeat(1001)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Ghi chú không được dài quá 1000 ký tự.")));
        inVietnamese(create("BORING", null).andExpect(status().isBadRequest()));
        inVietnamese(mvc.perform(post("/api/learning/ai-result-reports").with(user("learner").roles("CUSTOMER"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"subjectType\":\"ESSAY\",\"subjectId\":\"" + subjectId
                        + "\",\"reason\":\"OFFENSIVE\"}")).andExpect(status().isBadRequest()));
    }
}
