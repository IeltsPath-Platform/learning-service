package com.ieltspath.learning.api.gamification.controller;

import com.ieltspath.commonsecurity.config.CommonSecurityAutoConfiguration;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.application.gamification.usecase.HeartsUseCase;
import com.ieltspath.learning.application.gamification.usecase.StreakUseCase;
import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.InsufficientPointsException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** What a learner sees when a heart refill or a streak freeze cannot be paid for. */
@WebMvcTest(controllers = {HeartsController.class, StreakController.class}, properties = {
        "spring.cloud.config.enabled=false", "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"})
@Import(CommonSecurityAutoConfiguration.class)
class PointsPurchaseErrorsTest {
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
    @MockitoBean HeartsUseCase hearts;
    @MockitoBean StreakUseCase streak;
    final UUID learner = UUID.randomUUID();
    final String body = "{\"requestId\":\"" + UUID.randomUUID() + "\"}";

    @Test
    void aRefillWithTooFewPointsIsPaymentRequired() throws Exception {
        when(currentUser.requireUserId()).thenReturn(learner);
        when(hearts.refill(any(), any())).thenThrow(new InsufficientPointsException());

        mvc.perform(post("/api/learning/me/hearts/refill").contentType(MediaType.APPLICATION_JSON).content(body)
                        .with(user("learner").roles("CUSTOMER")))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_POINTS"));
    }

    @Test
    void aFreezeWithTooFewPointsIsPaymentRequired() throws Exception {
        when(currentUser.requireUserId()).thenReturn(learner);
        when(streak.buyFreeze(any(), any())).thenThrow(new InsufficientPointsException());

        mvc.perform(post("/api/learning/me/streak/freeze").contentType(MediaType.APPLICATION_JSON).content(body)
                        .with(user("learner").roles("CUSTOMER")))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_POINTS"));
    }

    @Test
    void whenAccessIsDownThePurchaseIsServiceUnavailable() throws Exception {
        when(currentUser.requireUserId()).thenReturn(learner);
        when(hearts.refill(any(), any())).thenThrow(new AccessUnavailableException(503));

        mvc.perform(post("/api/learning/me/hearts/refill").contentType(MediaType.APPLICATION_JSON).content(body)
                        .with(user("learner").roles("CUSTOMER")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("ACCESS_UNAVAILABLE"))
                .andExpect(jsonPath("$.message").value("Dịch vụ điểm thưởng tạm thời không khả dụng. Vui lòng thử lại sau."));
    }

    @Test
    void theStreakRulesErrorsKeepTheirCodes() throws Exception {
        when(currentUser.requireUserId()).thenReturn(learner);
        when(streak.buyFreeze(any(), any())).thenThrow(
                new LearningRequestException(409, "FREEZE_ALREADY_OWNED", "Bạn đã có sẵn vật phẩm bảo vệ chuỗi ngày học."));

        mvc.perform(post("/api/learning/me/streak/freeze").contentType(MediaType.APPLICATION_JSON).content(body)
                        .with(user("learner").roles("CUSTOMER")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FREEZE_ALREADY_OWNED"))
                .andExpect(jsonPath("$.message").value("Bạn đã có sẵn vật phẩm bảo vệ chuỗi ngày học."))
                .andExpect(jsonPath("$.detail").value("Bạn đã có sẵn vật phẩm bảo vệ chuỗi ngày học."));
    }

    @Test
    void aFreezeRequestWithoutARequestIdIsRejected() throws Exception {
        mvc.perform(post("/api/learning/me/streak/freeze").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .with(user("learner").roles("CUSTOMER")))
                .andExpect(status().isUnprocessableEntity());
    }
}
