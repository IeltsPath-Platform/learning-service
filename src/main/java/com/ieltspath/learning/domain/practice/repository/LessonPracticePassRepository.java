package com.ieltspath.learning.domain.practice.repository;

import com.ieltspath.learning.domain.practice.vo.PracticePassReason;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

public interface LessonPracticePassRepository {
    Map<UUID, PracticePassReason> findByLessons(UUID userId, Collection<UUID> lessonIds);
    void insertIfAbsent(UUID userId, Map<UUID, PracticePassReason> reasons);
}
