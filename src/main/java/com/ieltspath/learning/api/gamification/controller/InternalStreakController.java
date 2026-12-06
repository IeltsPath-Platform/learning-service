package com.ieltspath.learning.api.gamification.controller;

import com.ieltspath.learning.application.gamification.usecase.GetStreaksUseCase;
import com.ieltspath.learning.application.study.usecase.GetTargetBandsUseCase;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Service-to-service reads; the Gateway does not route {@code /internal/**}. */
@RestController
@RequestMapping("/internal/learning")
@RequiredArgsConstructor
public class InternalStreakController {
    private final GetStreaksUseCase streaks;
    private final GetTargetBandsUseCase targetBands;

    /**
     * The current streak and target band of each listed learner who has one, so a caller can show both beside a list
     * of profiles with one call.
     */
    @PostMapping("/streaks")
    public StreaksResponse streaks(@Valid @RequestBody StreaksRequest request) {
        List<LearnerStreak> foundStreaks = streaks.execute(request.userIds()).entrySet().stream()
                .map(entry -> new LearnerStreak(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparing(item -> item.userId().toString())).toList();
        List<LearnerTargetBand> foundBands = targetBands.execute(request.userIds()).entrySet().stream()
                .map(entry -> new LearnerTargetBand(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparing(item -> item.userId().toString())).toList();
        return new StreaksResponse(foundStreaks, foundBands);
    }

    public record StreaksRequest(@NotNull @Size(max = 100) List<UUID> userIds) {}

    public record StreaksResponse(List<LearnerStreak> streaks, List<LearnerTargetBand> targetBands) {}

    public record LearnerStreak(UUID userId, int currentDays) {}

    public record LearnerTargetBand(UUID userId, BigDecimal targetBand) {}
}
