package com.ieltspath.learning.api.gamification.dto.response;

import com.ieltspath.learning.domain.gamification.repository.BadgeRepository.Badge;

/** A badge of the catalog as the staff screen reads it after switching it on or off. */
public record BadgeResponse(String code, String name, String description, int rewardPoints, boolean active) {
    public static BadgeResponse from(Badge badge) {
        return new BadgeResponse(badge.code(), badge.name(), badge.description(), badge.rewardPoints(), badge.active());
    }
}
