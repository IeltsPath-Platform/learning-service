package com.ieltspath.learning.api.review.controller;

import com.ieltspath.commonsecurity.config.CommonSecurityAutoConfiguration;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.application.review.result.ReviewBasketResult;
import com.ieltspath.learning.application.review.result.ReviewBasketSummaryResult;
import com.ieltspath.learning.application.review.usecase.GetReviewBasketSummaryUseCase;
import com.ieltspath.learning.application.review.usecase.GetReviewBasketUseCase;
import com.ieltspath.learning.application.review.usecase.StartBasketReviewUseCase;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = ReviewBasketController.class, properties = {"spring.cloud.config.enabled=false",
        "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"})
@Import(CommonSecurityAutoConfiguration.class)
class ReviewBasketControllerTest {
    static final byte[] KEY = new byte[32];
    static { new SecureRandom().nextBytes(KEY); }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(KEY));
    }

    @Autowired MockMvc mvc;
    @MockitoBean CurrentUserProvider currentUser;
    @MockitoBean GetReviewBasketUseCase basket;
    @MockitoBean GetReviewBasketSummaryUseCase summary;
    @MockitoBean StartBasketReviewUseCase start;
    final UUID learner = UUID.randomUUID();
    final UUID point = UUID.randomUUID();

    @Test
    void weakWritingCriteriaAreAnAdditiveBasketGroup() throws Exception {
        UUID reviewId = UUID.randomUUID();
        when(currentUser.requireUserId()).thenReturn(learner);
        when(basket.execute(learner)).thenReturn(new ReviewBasketResult(List.of(), List.of(), List.of(), List.of(
                new ReviewBasketResult.OptionalItem(point, "DEMO_WRITING_CRITERION_LR", "Lexical Resource",
                        "WRITING", "PRIORITY", 0.0, null, "WRITING_CRITERION", true, reviewId))));

        mvc.perform(get("/api/learning/review-basket").with(user("customer").roles("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.required").isEmpty())
                .andExpect(jsonPath("$.consolidate").isEmpty())
                .andExpect(jsonPath("$.due").isEmpty())
                .andExpect(jsonPath("$.weak[0].knowledgePointId").value(point.toString()))
                .andExpect(jsonPath("$.weak[0].skill").value("WRITING"))
                .andExpect(jsonPath("$.weak[0].tier").value("PRIORITY"))
                .andExpect(jsonPath("$.weak[0].mastery").value(0.0))
                .andExpect(jsonPath("$.weak[0]").value(org.hamcrest.Matchers.hasKey("dueAt")))
                .andExpect(jsonPath("$.weak[0].dueAt").isEmpty())
                .andExpect(jsonPath("$.weak[0].reason").value("WRITING_CRITERION"))
                .andExpect(jsonPath("$.weak[0].hasUnrevealedSet").value(true))
                .andExpect(jsonPath("$.weak[0].reviewId").value(reviewId.toString()));
    }

    @Test
    void theBasketUsesTheVerifiedIdentityAndShowsThreeGroups() throws Exception {
        when(currentUser.requireUserId()).thenReturn(learner);
        when(basket.execute(learner)).thenReturn(new ReviewBasketResult(List.of(),
                List.of(new ReviewBasketResult.OptionalItem(point, "KP", "Point", "READING", "CONSOLIDATE", 0.65,
                        Instant.parse("2026-10-20T00:00:00Z"), "CONSOLIDATE", true, null)), List.of()));

        mvc.perform(get("/api/learning/review-basket").with(user("customer").roles("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.required").isEmpty())
                .andExpect(jsonPath("$.consolidate[0].knowledgePointId").value(point.toString()))
                .andExpect(jsonPath("$.consolidate[0].reason").value("CONSOLIDATE"))
                .andExpect(jsonPath("$.consolidate[0].hasUnrevealedSet").value(true))
                .andExpect(jsonPath("$.due").isEmpty());
        verify(basket).execute(learner);
    }

    @Test
    void theSummaryGivesTheRequiredAndDueCountsOfTheVerifiedLearnerOnly() throws Exception {
        when(currentUser.requireUserId()).thenReturn(learner);
        when(summary.execute(learner)).thenReturn(new ReviewBasketSummaryResult(2, 5));

        mvc.perform(get("/api/learning/review-basket/summary").with(user("customer").roles("CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.required").value(2))
                .andExpect(jsonPath("$.due").value(5))
                .andExpect(jsonPath("$.length()").value(2));
        verify(summary).execute(learner);
        verifyNoInteractions(basket);
    }

    @Test
    void startMapsAMissingSetTo409() throws Exception {
        when(currentUser.requireUserId()).thenReturn(learner);
        when(start.execute(learner, point)).thenThrow(
                new LearningRequestException(409, "NO_UNREVEALED_SET", "No practice set is left"));

        mvc.perform(post("/api/learning/review-basket/" + point + "/start").with(user("customer").roles("CUSTOMER")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NO_UNREVEALED_SET"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "EXAMINER", "CONTENT_AUTHOR"})
    void onlyACustomerUsesTheBasket(String role) throws Exception {
        mvc.perform(get("/api/learning/review-basket").with(user("staff").roles(role))).andExpect(status().isForbidden());
        mvc.perform(get("/api/learning/review-basket/summary").with(user("staff").roles(role)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/learning/review-basket/" + point + "/start").with(user("staff").roles(role)))
                .andExpect(status().isForbidden());
        verifyNoInteractions(basket, summary, start);
    }

    @Test
    void unauthenticatedCallersAreRejected() throws Exception {
        mvc.perform(get("/api/learning/review-basket")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/learning/review-basket/summary")).andExpect(status().isUnauthorized());
    }
}
