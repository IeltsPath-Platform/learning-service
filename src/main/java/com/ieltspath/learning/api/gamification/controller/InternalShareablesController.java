package com.ieltspath.learning.api.gamification.controller;

import com.ieltspath.learning.application.gamification.usecase.BadgesUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The achievements a learner may share to the community feed, so Community can check a share request against what the
 * learner really earned. Service-to-service only; the Gateway does not route {@code /internal/**}.
 */
@RestController
@RequestMapping("/internal/learning/users/{userId}/shareables")
@RequiredArgsConstructor
public class InternalShareablesController {
    static final String BADGE = "BADGE";

    private final BadgesUseCase badges;

    @GetMapping
    public ShareablesResponse shareables(@PathVariable UUID userId) {
        return new ShareablesResponse(badges.shareable(userId).stream()
                .map(item -> new Shareable(BADGE, item.code(), item.target(), item.awardedAt())).toList());
    }

    public record ShareablesResponse(List<Shareable> items) {}

    /** {@code value} is the count a badge asks for, such as 30 for a 30-day streak; null when it counts nothing. */
    public record Shareable(String type, String code, Integer value, Instant achievedAt) {}
}
