package com.ieltspath.learning.api.staff.controller;

import com.ieltspath.commonsecurity.config.CommonSecurityAutoConfiguration;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.shared.exception.GlobalExceptionHandler;
import com.ieltspath.learning.api.staff.exception.AiResultReportRequestExceptionHandler;
import com.ieltspath.learning.application.staff.exception.AiResultReportException;
import com.ieltspath.learning.application.staff.result.AiResultReportDetail;
import com.ieltspath.learning.application.staff.result.AiResultReportPage;
import com.ieltspath.learning.application.staff.result.AiResultReportView;
import com.ieltspath.learning.application.staff.usecase.CreateAiResultReportUseCase;
import com.ieltspath.learning.application.staff.usecase.GetAiResultReportDetailUseCase;
import com.ieltspath.learning.application.staff.usecase.GetAiResultReportUseCase;
import com.ieltspath.learning.application.staff.usecase.ListAiResultReportsUseCase;
import com.ieltspath.learning.application.staff.usecase.ResolveAiResultReportUseCase;
import com.ieltspath.learning.domain.staff.vo.AiResultReportDecision;
import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultReportStatus;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {AiResultReportController.class, AiResultReportAdminController.class}, properties = {
        "spring.cloud.config.enabled=false", "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"})
@Import({CommonSecurityAutoConfiguration.class, GlobalExceptionHandler.class,
        AiResultReportRequestExceptionHandler.class})
class AiResultReportControllerTest {
    static final byte[] KEY = new byte[32];
    static {
        new SecureRandom().nextBytes(KEY);
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(KEY));
    }

    @Autowired MockMvc mvc;
    @MockitoBean CurrentUserProvider currentUser;
    @MockitoBean CreateAiResultReportUseCase create;
    @MockitoBean GetAiResultReportUseCase get;
    @MockitoBean ListAiResultReportsUseCase list;
    @MockitoBean GetAiResultReportDetailUseCase detail;
    @MockitoBean ResolveAiResultReportUseCase resolve;

    final UUID learner = UUID.randomUUID();
    final UUID staff = UUID.randomUUID();
    final UUID subjectId = UUID.randomUUID();
    final UUID reportId = UUID.randomUUID();
    final Instant created = Instant.parse("2026-12-02T08:00:00Z");

    @BeforeEach
    void identity() {
        when(currentUser.requireUserId()).thenReturn(learner);
    }

    private AiResultReportView pendingView() {
        return new AiResultReportView(reportId, AiResultSubjectType.WRITING_SUBMISSION, subjectId,
                AiResultReportReason.WRONG_SCORE, "Band quá thấp", AiResultReportStatus.PENDING, null, null, 0, created, null, java.time.Instant.parse("2026-12-05T08:00:00Z"));
    }

    private String body(String reason, String note) {
        return "{\"subjectType\":\"WRITING_SUBMISSION\",\"subjectId\":\"" + subjectId + "\",\"reason\":\"" + reason
                + "\"" + (note == null ? "" : ",\"note\":\"" + note + "\"") + "}";
    }

    @Test
    void aLearnerReportsAResultAndGetsTheReportView() throws Exception {
        when(create.execute(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId,
                AiResultReportReason.WRONG_SCORE, "Band quá thấp")).thenReturn(pendingView());

        mvc.perform(post("/api/learning/ai-result-reports").with(user("learner").roles("CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content(body("WRONG_SCORE", "Band quá thấp")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(reportId.toString()))
                .andExpect(jsonPath("$.subjectType").value("WRITING_SUBMISSION"))
                .andExpect(jsonPath("$.subjectId").value(subjectId.toString()))
                .andExpect(jsonPath("$.reason").value("WRONG_SCORE"))
                .andExpect(jsonPath("$.note").value("Band quá thấp"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.resolutionNote").doesNotExist())
                .andExpect(jsonPath("$.refundedPoints").value(0))
                .andExpect(jsonPath("$.createdAt").exists())
                .andExpect(jsonPath("$.resolvedAt").doesNotExist());
    }

    @Test
    void onlyALearnerCanReportOrReadTheirReport() throws Exception {
        mvc.perform(post("/api/learning/ai-result-reports").contentType(MediaType.APPLICATION_JSON)
                .content(body("OFFENSIVE", null))).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/learning/ai-result-reports").with(user("examiner").roles("EXAMINER"))
                .contentType(MediaType.APPLICATION_JSON).content(body("OFFENSIVE", null))).andExpect(status().isForbidden());
        mvc.perform(get("/api/learning/ai-result-reports?subjectType=WRITING_SUBMISSION&subjectId=" + subjectId)
                .with(user("examiner").roles("EXAMINER"))).andExpect(status().isForbidden());
        verifyNoInteractions(create, get);
    }

    @Test
    void aLearnerReadsTheirReportOfAResult() throws Exception {
        when(get.execute(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(pendingView());

        mvc.perform(get("/api/learning/ai-result-reports?subjectType=WRITING_SUBMISSION&subjectId=" + subjectId)
                        .with(user("learner").roles("CUSTOMER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(reportId.toString()));
    }

    @Test
    void aResultWithoutAReportIsNotFoundWithItsStableCode() throws Exception {
        when(get.execute(any(), any(), any())).thenThrow(new AiResultReportException(404,
                "AI_RESULT_REPORT_NOT_FOUND", "Bạn chưa báo cáo kết quả này."));

        mvc.perform(get("/api/learning/ai-result-reports?subjectType=SPEAKING_SUBMISSION&subjectId=" + subjectId)
                        .with(user("learner").roles("CUSTOMER")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.details.code").value("AI_RESULT_REPORT_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Bạn chưa báo cáo kết quả này."));
    }

    @Test
    void aRefusedReportCarriesItsCodeItsVietnameseMessageAndTheExistingReportId() throws Exception {
        when(create.execute(any(), any(), any(), any(), any())).thenThrow(new AiResultReportException(409,
                "AI_RESULT_ALREADY_REPORTED", "Bạn đã báo cáo kết quả này rồi.", Map.of("reportId", reportId.toString())));

        mvc.perform(post("/api/learning/ai-result-reports").with(user("learner").roles("CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content(body("WRONG_SCORE", null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.details.code").value("AI_RESULT_ALREADY_REPORTED"))
                .andExpect(jsonPath("$.details.reportId").value(reportId.toString()))
                .andExpect(jsonPath("$.message").value("Bạn đã báo cáo kết quả này rồi."));
    }

    @Test
    void aMissingResultAndAResultNotYetGradedUseTheirContractCodes() throws Exception {
        when(create.execute(any(), any(), any(), any(), any()))
                .thenThrow(new AiResultReportException(404, "AI_RESULT_NOT_FOUND", "Không tìm thấy kết quả chấm này."))
                .thenThrow(new AiResultReportException(409, "AI_RESULT_NOT_REPORTABLE", "Chưa thể báo cáo."));

        mvc.perform(post("/api/learning/ai-result-reports").with(user("learner").roles("CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content(body("WRONG_SCORE", null)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.details.code").value("AI_RESULT_NOT_FOUND"));
        mvc.perform(post("/api/learning/ai-result-reports").with(user("learner").roles("CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content(body("WRONG_SCORE", null)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.details.code").value("AI_RESULT_NOT_REPORTABLE"));
    }

    @Test
    void invalidReportsAreBadRequestsWithAVietnameseMessageAndNeverReachTheUseCase() throws Exception {
        String unknownReason = body("BORING", null);
        String unknownType = "{\"subjectType\":\"ESSAY\",\"subjectId\":\"" + subjectId + "\",\"reason\":\"OTHER\",\"note\":\"x\"}";
        String longNote = body("WRONG_FEEDBACK", "x".repeat(1001));
        String otherWithoutNote = body("OTHER", "   ");
        String missingSubject = "{\"subjectType\":\"WRITING_SUBMISSION\",\"reason\":\"OFFENSIVE\"}";

        for (String invalid : new String[]{unknownReason, unknownType, longNote, otherWithoutNote, missingSubject}) {
            mvc.perform(post("/api/learning/ai-result-reports").with(user("learner").roles("CUSTOMER"))
                            .contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.matchesPattern(".*[ạảãàáâấầẩẫậăắằẳẵặẹẻẽèéêếềểễệỉĩịọỏõòóôốồổỗộơớờởỡợụủũùúưứừửữựỳýỷỹỵđ].*")));
        }
        mvc.perform(post("/api/learning/ai-result-reports").with(user("learner").roles("CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content(longNote))
                .andExpect(jsonPath("$.message").value("Ghi chú không được dài quá 1000 ký tự."))
                .andExpect(jsonPath("$.details.note").value("Ghi chú không được dài quá 1000 ký tự."));
        mvc.perform(post("/api/learning/ai-result-reports").with(user("learner").roles("CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content(otherWithoutNote))
                .andExpect(jsonPath("$.message").value("Vui lòng nhập ghi chú khi chọn lý do Khác."));
        mvc.perform(get("/api/learning/ai-result-reports?subjectType=ESSAY&subjectId=" + subjectId)
                        .with(user("learner").roles("CUSTOMER")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(create, get);
    }

    @Test
    void anExaminerReadsTheReportWithTheLearnerTheTextAndTheAiResult() throws Exception {
        var report = new AiResultReportView(reportId, AiResultSubjectType.WRITING_SUBMISSION, subjectId,
                AiResultReportReason.WRONG_SCORE, null, AiResultReportStatus.PENDING, null, null, 0, created, null, java.time.Instant.parse("2026-12-05T08:00:00Z"));
        when(detail.execute(reportId)).thenReturn(new AiResultReportDetail(report, learner, "Some people think...",
                "My essay", new BigDecimal("5.0"), Map.of("summary", "Tóm tắt")));

        mvc.perform(get("/api/learning/admin/ai-result-reports/" + reportId).with(user("examiner").roles("EXAMINER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(reportId.toString()))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.learnerId").value(learner.toString()))
                .andExpect(jsonPath("$.question").value("Some people think..."))
                .andExpect(jsonPath("$.text").value("My essay"))
                .andExpect(jsonPath("$.overallBand").value(5.0))
                .andExpect(jsonPath("$.result.summary").value("Tóm tắt"));
    }

    @Test
    void anExaminerResolvesAReport() throws Exception {
        when(currentUser.requireUserId()).thenReturn(staff);
        var accepted = new AiResultReportView(reportId, AiResultSubjectType.WRITING_SUBMISSION, subjectId,
                AiResultReportReason.WRONG_SCORE, null, AiResultReportStatus.ACCEPTED, AiResultReportFault.SCORE, "Đã xem lại", 3, created,
                Instant.parse("2026-12-02T09:00:00Z"), java.time.Instant.parse("2026-12-05T08:00:00Z"));
        when(resolve.execute(staff, reportId, AiResultReportDecision.ACCEPT, AiResultReportFault.SCORE,
                "Đã xem lại")).thenReturn(accepted);

        mvc.perform(post("/api/learning/admin/ai-result-reports/" + reportId + "/resolution")
                        .with(user("examiner").roles("EXAMINER")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\",\"fault\":\"SCORE\",\"note\":\"Đã xem lại\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.fault").value("SCORE"))
                .andExpect(jsonPath("$.resolutionNote").value("Đã xem lại"))
                .andExpect(jsonPath("$.refundedPoints").value(3))
                .andExpect(jsonPath("$.resolvedAt").exists());
    }

    @Test
    void aReportAlreadyResolvedIsAConflictWithItsCode() throws Exception {
        when(currentUser.requireUserId()).thenReturn(staff);
        when(resolve.execute(any(), any(), any(), any(), anyString())).thenThrow(new AiResultReportException(409,
                "AI_RESULT_REPORT_RESOLVED", "Báo cáo này đã được xử lý."));

        mvc.perform(post("/api/learning/admin/ai-result-reports/" + reportId + "/resolution")
                        .with(user("examiner").roles("EXAMINER")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"DISMISS\",\"note\":\"Không đổi\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.details.code").value("AI_RESULT_REPORT_RESOLVED"))
                .andExpect(jsonPath("$.message").value("Báo cáo này đã được xử lý."));
    }

    @Test
    void aResolutionNeedsADecisionAndANoteOfAtMostAThousandCharacters() throws Exception {
        String[] invalid = {"{\"decision\":\"ACCEPT\",\"fault\":\"SCORE\"}",
                "{\"decision\":\"ACCEPT\",\"fault\":\"SCORE\",\"note\":\"  \"}",
                "{\"decision\":\"MAYBE\",\"note\":\"x\"}", "{\"note\":\"x\"}",
                "{\"decision\":\"ACCEPT\",\"fault\":\"BOTH\",\"note\":\"x\"}",
                "{\"decision\":\"DISMISS\",\"note\":\"" + "x".repeat(1001) + "\"}"};
        for (String content : invalid) {
            mvc.perform(post("/api/learning/admin/ai-result-reports/" + reportId + "/resolution")
                            .with(user("examiner").roles("EXAMINER")).contentType(MediaType.APPLICATION_JSON)
                            .content(content))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(resolve);
    }

    @Test
    void acceptingNeedsTheFaultAndSaysSoInVietnamese() throws Exception {
        mvc.perform(post("/api/learning/admin/ai-result-reports/" + reportId + "/resolution")
                        .with(user("examiner").roles("EXAMINER")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ACCEPT\",\"note\":\"Đã xem lại\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Vui lòng chọn lỗi của AI: điểm số hoặc nhận xét."));
        verifyNoInteractions(resolve);
    }

    @Test
    void aDismissalNeedsNoFaultAndAFaultSentWithItIsPassedOnForTheUseCaseToIgnore() throws Exception {
        when(currentUser.requireUserId()).thenReturn(staff);
        var dismissed = new AiResultReportView(reportId, AiResultSubjectType.WRITING_SUBMISSION, subjectId,
                AiResultReportReason.WRONG_SCORE, null, AiResultReportStatus.DISMISSED, null, "Điểm hợp lý", 0, created,
                Instant.parse("2026-12-02T09:00:00Z"), java.time.Instant.parse("2026-12-05T08:00:00Z"));
        when(resolve.execute(any(), any(), eq(AiResultReportDecision.DISMISS), any(), anyString())).thenReturn(dismissed);

        mvc.perform(post("/api/learning/admin/ai-result-reports/" + reportId + "/resolution")
                        .with(user("examiner").roles("EXAMINER")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"DISMISS\",\"note\":\"Điểm hợp lý\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DISMISSED"))
                .andExpect(jsonPath("$.fault").doesNotExist());
        mvc.perform(post("/api/learning/admin/ai-result-reports/" + reportId + "/resolution")
                        .with(user("examiner").roles("EXAMINER")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"DISMISS\",\"fault\":\"SCORE\",\"note\":\"Điểm hợp lý\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void aLearnerListsTheirReportsNewestFirstWithAPromptPreview() throws Exception {
        UUID attempt = UUID.randomUUID();
        var accepted = new AiResultReportView(reportId, AiResultSubjectType.SPEAKING_SUBMISSION, subjectId,
                AiResultReportReason.WRONG_FEEDBACK, null, AiResultReportStatus.ACCEPTED, AiResultReportFault.FEEDBACK,
                "Nhận xét chưa phù hợp", 5, created, Instant.parse("2026-12-02T09:00:00Z"), java.time.Instant.parse("2026-12-05T08:00:00Z"));
        when(list.execute(learner, 1, 10)).thenReturn(new AiResultReportPage(List.of(
                new AiResultReportPage.Item(accepted, "IELTS Speaking Part 1", null),
                new AiResultReportPage.Item(pendingView(), "Describe the chart", attempt)), 1, 10, true));

        mvc.perform(get("/api/learning/ai-result-reports/mine?page=1&size=10").with(user("learner").roles("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1)).andExpect(jsonPath("$.size").value(10))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(reportId.toString()))
                .andExpect(jsonPath("$.items[0].subjectType").value("SPEAKING_SUBMISSION"))
                .andExpect(jsonPath("$.items[0].status").value("ACCEPTED"))
                .andExpect(jsonPath("$.items[0].fault").value("FEEDBACK"))
                .andExpect(jsonPath("$.items[0].refundedPoints").value(5))
                .andExpect(jsonPath("$.items[0].promptPreview").value("IELTS Speaking Part 1"))
                .andExpect(jsonPath("$.items[0].attemptId").doesNotExist())
                .andExpect(jsonPath("$.items[1].promptPreview").value("Describe the chart"))
                .andExpect(jsonPath("$.items[1].attemptId").value(attempt.toString()));
    }

    @Test
    void theListDefaultsToTheFirstPageOfTwentyAndIsForLearnersOnly() throws Exception {
        when(list.execute(learner, 0, 20)).thenReturn(new AiResultReportPage(List.of(), 0, 20, false));

        mvc.perform(get("/api/learning/ai-result-reports/mine").with(user("learner").roles("CUSTOMER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0))
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get("/api/learning/ai-result-reports/mine").with(user("examiner").roles("EXAMINER")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/learning/ai-result-reports/mine")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/learning/ai-result-reports/mine?page=x").with(user("learner").roles("CUSTOMER")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void onlyAnExaminerReadsOrResolvesReports() throws Exception {
        for (String role : new String[]{"CUSTOMER", "ADMIN", "CONTENT_AUTHOR", "SALES_STAFF"}) {
            mvc.perform(get("/api/learning/admin/ai-result-reports/" + reportId).with(user("other").roles(role)))
                    .andExpect(status().isForbidden());
            mvc.perform(post("/api/learning/admin/ai-result-reports/" + reportId + "/resolution")
                            .with(user("other").roles(role)).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"decision\":\"ACCEPT\",\"fault\":\"SCORE\",\"note\":\"x\"}"))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/learning/admin/ai-result-reports/" + reportId)).andExpect(status().isUnauthorized());
        verifyNoInteractions(detail, resolve);
    }
}
