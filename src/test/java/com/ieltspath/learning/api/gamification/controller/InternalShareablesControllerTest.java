package com.ieltspath.learning.api.gamification.controller;

import com.ieltspath.commonsecurity.config.CommonSecurityAutoConfiguration;
import com.ieltspath.learning.application.gamification.usecase.BadgesUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = InternalShareablesController.class, properties = {
        "spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"
})
@ImportAutoConfiguration(CommonSecurityAutoConfiguration.class)
class InternalShareablesControllerTest {
    private static final byte[] KEY = new byte[32];
    static { new SecureRandom().nextBytes(KEY); }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(KEY));
    }

    @Autowired MockMvc mockMvc;
    @MockitoBean BadgesUseCase badges;

    @Test
    @WithMockUser(roles = "CUSTOMER")
    void listsTheBadgesTheLearnerMayShare() throws Exception {
        UUID learner = UUID.randomUUID();
        Instant awardedAt = Instant.parse("2026-11-30T08:00:00Z");
        when(badges.shareable(learner)).thenReturn(List.of(
                new BadgesUseCase.Shareable("STREAK_30", 30, awardedAt),
                new BadgesUseCase.Shareable("COURSE_PASSED", null, awardedAt)));

        mockMvc.perform(get("/internal/learning/users/{id}/shareables", learner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].type").value("BADGE"))
                .andExpect(jsonPath("$.items[0].code").value("STREAK_30"))
                .andExpect(jsonPath("$.items[0].value").value(30))
                .andExpect(jsonPath("$.items[0].achievedAt").value("2026-11-30T08:00:00Z"))
                .andExpect(jsonPath("$.items[1].value").doesNotExist());
    }

    @Test
    void anonymousCallersAreRefused() throws Exception {
        mockMvc.perform(get("/internal/learning/users/{id}/shareables", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(badges);
    }
}
