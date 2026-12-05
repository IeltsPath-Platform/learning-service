package com.ieltspath.learning.application.practice.usecase;

import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.practice.result.LessonPracticeSetsResult;
import com.ieltspath.learning.application.practice.service.PracticeAccess;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.curriculum.service.LessonAccessGate;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.practice.vo.PracticeStatus;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.Optional;

@Service
public class GetLessonPracticeSetsUseCase {
    private final CurriculumContent curriculumContent;
    private final PracticeContent practiceContent;
    private final LessonAccess lessons;
    private final PracticeAccess access;
    private final PracticeProgress progress;
    private final PracticeAttemptRepository attempts;
    private final ReviewItemRepository reviews;

    public GetLessonPracticeSetsUseCase(CurriculumContent curriculumContent, PracticeContent practiceContent, LessonAccess lessons, PracticeAccess access,
                                        PracticeProgress progress, PracticeAttemptRepository attempts,
                                        ReviewItemRepository reviews) {
        this.curriculumContent = curriculumContent;
        this.practiceContent = practiceContent;
        this.lessons = lessons;
        this.access = access;
        this.progress = progress;
        this.attempts = attempts;
        this.reviews = reviews;
    }

    public LessonPracticeSetsResult execute(UUID userId, UUID lessonId) {
        return execute(userId, lessonId, Optional.empty());
    }

    /** {@code skill} narrows the listed sets to those of that one skill; clearance always counts every set. */
    public LessonPracticeSetsResult execute(UUID userId, UUID lessonId, Optional<LearningSkill> skill) {
        lessons.authorizePracticeSets(userId, lessonId);
        var lesson = curriculumContent.getLesson(lessonId);
        var allSets = practiceContent.lessonPracticeSets(lessonId);
        var sets = skill.isEmpty() ? allSets : allSets.stream()
                .filter(set -> set.skills().equals(Set.of(skill.get()))).toList();
        boolean completed = access.completed(userId, lessonId);
        boolean blocked = !LessonAccessGate.blocking(reviews.findPending(userId), lesson.skills()).isEmpty();
        var clearance = progress.forLesson(userId, lessonId, completed, allSets);
        var summaries = attempts.summarizeForLesson(userId, lessonId,
                sets.stream().map(LearningContentClient.LessonPracticeSet::packageId).toList());
        Set<UUID> revealed = attempts.revealedPackageIds(userId,
                sets.stream().map(LearningContentClient.LessonPracticeSet::packageId).toList());
        Map<UUID, PracticeAttemptRepository.PackageSummary> byPackage = new HashMap<>();
        for (var summary : summaries) byPackage.put(summary.packageId(), summary);
        List<LessonPracticeSetsResult.Item> items = new ArrayList<>();
        for (var set : sets) {
            var summary = byPackage.get(set.packageId());
            String status = !completed || blocked ? "LOCKED"
                    : summary != null && summary.open() ? "IN_PROGRESS"
                    : summary != null && summary.passed() ? "PASSED"
                    : summary != null && summary.attempted() ? "ATTEMPTED" : "AVAILABLE";
            items.add(new LessonPracticeSetsResult.Item(set.packageId(), set.code(), set.title(),
                    set.questionCount(), set.requiredFeatureKey() == null ? "FREE" : "PREMIUM", status,
                    summary == null ? null : summary.bestPercent(),
                    summary == null ? null : summary.lastAttemptId(), revealed.contains(set.packageId()),
                    set.skills().stream().sorted().toList()));
        }
        return new LessonPracticeSetsResult(lessonId, lesson.skill(), completed, clearance.status(),
                clearance.reason(), List.copyOf(items), lesson.skills().stream().sorted().toList());
    }
}
