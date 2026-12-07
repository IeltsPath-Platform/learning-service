package com.ieltspath.learning.application.curriculum.service;

import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Block;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson;
import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonPracticeSet;
import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonSummary;
import com.ieltspath.learning.domain.curriculum.aggregate.LessonProgress;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * What finishes a lesson, in one place for every path that can: an exercise block passed, an essay graded, an essay sent
 * to an examiner, the learner's explicit completion, and opening a lesson. A lesson is complete when every exercise block
 * passed and every writing block is done (see {@link WritingSubmissionRepository#doneBlocks}). A writing block that is done
 * is recorded as passed in the learner's progress, like an exercise block.
 *
 * <p>Finishing a lesson needs three things from Content (the lesson, the lessons of its topic, the Practice sets of the
 * lesson). They are read with {@link #read} before the transaction opens; the methods that write take them as
 * {@link Facts} and never call Content. Those methods run in the caller's transaction with the learner's lock held.
 */
@Component
public class LessonCompletion {
    private static final Logger log = LoggerFactory.getLogger(LessonCompletion.class);

    private final CurriculumContent content;
    private final LessonAccess access;
    private final LessonProgressRepository lessons;
    private final WritingSubmissionRepository essays;
    private final PracticeProgress practice;
    private final TopicCompletion topicCompletion;
    private final Clock clock = Clock.systemUTC();

    public LessonCompletion(CurriculumContent content, LessonAccess access, LessonProgressRepository lessons,
                            WritingSubmissionRepository essays, PracticeProgress practice,
                            TopicCompletion topicCompletion) {
        this.content = content;
        this.access = access;
        this.lessons = lessons;
        this.essays = essays;
        this.practice = practice;
        this.topicCompletion = topicCompletion;
    }

    /** What completing {@code lesson} asks other services for, read beforehand. */
    public record Facts(Lesson lesson, List<LessonSummary> summaries, List<LessonPracticeSet> practiceSets) {
    }

    /** Reads the facts of a lesson; call it with no transaction open. */
    public Facts read(UUID lessonId) {
        return read(content.getLesson(lessonId));
    }

    /** As {@link #read(UUID)} for a lesson already read. */
    public Facts read(Lesson lesson) {
        return new Facts(lesson, content.getTopicLessons(lesson.topicId()), practice.lessonSets(lesson.lessonId()));
    }

    /**
     * The facts needed to record that the writing block is done, or empty when the learner's progress already holds the
     * block (nothing to record), or when Content did not answer: the grade or the review request is already safe, and
     * opening the lesson records the block later ({@link #readToHeal}). Call it with no transaction open.
     */
    public Optional<Facts> readToRecord(UUID userId, UUID lessonId, UUID blockId) {
        // A completed lesson is never touched by a writing block, and a block already recorded needs nothing more.
        boolean nothingToRecord = lessons.find(userId, lessonId)
                .filter(progress -> progress.isCompleted() || progress.hasPassed(blockId)).isPresent();
        if (nothingToRecord) return Optional.empty();
        try {
            return Optional.of(read(lessonId));
        } catch (RuntimeException unavailable) {
            log.warn("A finished writing block was not recorded, Content did not answer: lessonId={}, blockId={}, "
                    + "errorType={}", lessonId, blockId, unavailable.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /**
     * The facts needed to heal the progress of a lesson being opened, or empty when it needs nothing: a writing block is
     * done but not recorded, or the lesson has all it needs but was not completed. The lesson and its topic's lessons are
     * already in hand; only the Practice sets are read. A failed read leaves the healing for the next time.
     */
    public Optional<Facts> readToHeal(UUID userId, Lesson lesson, List<LessonSummary> summaries) {
        List<UUID> writing = writingBlockIds(lesson);
        if (writing.isEmpty()) return Optional.empty();
        LessonProgress progress = lessons.find(userId, lesson.lessonId()).orElse(null);
        if (LessonAccess.completed(progress)) return Optional.empty();
        Set<UUID> passed = new HashSet<>();
        if (progress != null) passed.addAll(progress.passedBlockIds());
        Set<UUID> done = essays.doneBlocks(userId, writing);
        boolean unrecorded = !passed.containsAll(done);
        passed.addAll(done);
        boolean finishable = done.containsAll(writing) && exercisesPassed(lesson, passed);
        if (!unrecorded && !finishable) return Optional.empty();
        try {
            return Optional.of(new Facts(lesson, summaries, practice.lessonSets(lesson.lessonId())));
        } catch (RuntimeException unavailable) {
            log.warn("Lesson progress was not healed, Content did not answer: lessonId={}, errorType={}",
                    lesson.lessonId(), unavailable.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** The practice sets of a lesson; read before the transaction opens. */
    public List<LessonPracticeSet> practiceSets(UUID lessonId) {
        return practice.lessonSets(lessonId);
    }

    public static List<UUID> writingBlockIds(Lesson lesson) {
        return lesson.blocks().stream().filter(Block::isEssay).map(Block::blockId).toList();
    }

    /** True when every writing block of the lesson is done; a lesson without one has nothing to wait for. */
    public boolean writingDone(UUID userId, Lesson lesson) {
        List<UUID> writing = writingBlockIds(lesson);
        return writing.isEmpty() || essays.doneBlocks(userId, writing).containsAll(writing);
    }

    /** Every exercise block passed (in {@code passed}) and every writing block done. */
    public boolean requirementsMet(UUID userId, Lesson lesson, Set<UUID> passed) {
        return exercisesPassed(lesson, passed) && writingDone(userId, lesson);
    }

    private static boolean exercisesPassed(Lesson lesson, Set<UUID> passed) {
        return lesson.blocks().stream().filter(Block::isExercise).allMatch(block -> passed.contains(block.blockId()));
    }

    /**
     * The writing block is done: records it as passed and completes the lesson when nothing else is missing. A lesson
     * completed earlier is left alone. Under the learner's lock, in a transaction, with no Content call.
     *
     * @return true when this call completed the lesson
     */
    public boolean recordWriting(UUID userId, Facts facts, UUID blockId) {
        if (!essays.doneBlocks(userId, List.of(blockId)).contains(blockId)) return false;
        LessonProgress progress = access.refresh(userId, facts.lesson(), null);
        if (LessonAccess.completed(progress)) return false;
        progress.passBlock(blockId);
        boolean completed = requirementsMet(userId, facts.lesson(), progress.passedBlockIds())
                && progress.complete(clock.instant());
        lessons.save(progress);
        if (completed) onCompleted(userId, facts.lesson(), facts.summaries(), facts.practiceSets());
        return completed;
    }

    /**
     * Opening a lesson: records every writing block that is done but missing from the progress, and completes the lesson
     * when it has all it needs. Under the learner's lock, in a transaction, with no Content call.
     */
    public void heal(UUID userId, Facts facts, LessonProgress progress) {
        Lesson lesson = facts.lesson();
        if (LessonAccess.completed(progress) || writingBlockIds(lesson).isEmpty()) return;
        boolean recorded = false;
        for (UUID blockId : essays.doneBlocks(userId, writingBlockIds(lesson))) recorded |= progress.passBlock(blockId);
        boolean completed = requirementsMet(userId, lesson, progress.passedBlockIds())
                && progress.complete(clock.instant());
        if (recorded || completed) lessons.save(progress);
        if (completed) onCompleted(userId, lesson, facts.summaries(), facts.practiceSets());
    }

    /** A lesson was just completed: its Practice pass is refreshed and its topic is checked. */
    public void onCompleted(UUID userId, Lesson lesson, List<LessonSummary> summaries,
                            List<LessonPracticeSet> practiceSets) {
        practice.refreshPassForLesson(userId, lesson.lessonId(), practiceSets);
        topicCompletion.onLessonCompleted(userId, lesson.topicId(), summaries);
    }

    /**
     * The review that made a writing block done is gone. When no other essay keeps the block done, the block is taken
     * back and, if it had finished the lesson, so is the completion (and the topic's pass, when it came from the
     * lessons). A lesson completed before its writing blocks counted has no recorded block and keeps its completion. No
     * Content is read. Under the learner's lock, in a transaction.
     */
    public void revokeWriting(UUID userId, UUID lessonId, UUID blockId) {
        LessonProgress progress = lessons.find(userId, lessonId).orElse(null);
        if (progress == null || !progress.hasPassed(blockId)) return;
        if (essays.doneBlocks(userId, List.of(blockId)).contains(blockId)) return;
        progress.unpassBlock(blockId);
        boolean uncompleted = progress.uncomplete();
        lessons.revoke(progress);
        if (uncompleted) topicCompletion.onLessonRevoked(userId, progress.topicId());
    }
}
