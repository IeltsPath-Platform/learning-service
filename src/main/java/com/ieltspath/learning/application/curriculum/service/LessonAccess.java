package com.ieltspath.learning.application.curriculum.service;

import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson;
import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonSummary;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.curriculum.aggregate.LessonProgress;
import com.ieltspath.learning.domain.curriculum.entity.TopicProgress;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.curriculum.service.LessonAccessGate;
import com.ieltspath.learning.domain.curriculum.vo.TopicStatus;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.vo.MasteryHistory;
import com.ieltspath.learning.domain.practice.vo.PracticeStatus;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.Set;
import java.util.stream.Collectors;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.shared.service.PaywallGate;
import com.ieltspath.learning.application.study.service.RecordCourseStudyActivity;

/**
 * The one lesson gate shared by reading a lesson, exercise and essay submissions, and completion: pending review,
 * then topic, then earlier lessons, then the Practice of those lessons. Callers hold the learner's lock.
 */
@Component
public class LessonAccess {
    private final CurriculumContent curriculumContent;
    private final PracticeContent practiceContent;
    private final LessonProgressRepository lessons;
    private final LearnerCurriculumRepository curricula;
    private final ReviewItemRepository reviews;
    private final KnowledgeEvidenceRepository evidence;
    private final RefreshLearningTopicsUseCase refreshTopics;
    private final PracticeProgress practice;
    private final RecordCourseStudyActivity courseActivity;
    private final PaywallGate paywall;
    private final LessonAccessGate gate = new LessonAccessGate();

    public LessonAccess(CurriculumContent curriculumContent, PracticeContent practiceContent, LessonProgressRepository lessons,
                        LearnerCurriculumRepository curricula, ReviewItemRepository reviews,
                        KnowledgeEvidenceRepository evidence, RefreshLearningTopicsUseCase refreshTopics,
                        PracticeProgress practice, RecordCourseStudyActivity courseActivity, PaywallGate paywall) {
        this.curriculumContent = curriculumContent;
        this.practiceContent = practiceContent;
        this.lessons = lessons;
        this.curricula = curricula;
        this.reviews = reviews;
        this.evidence = evidence;
        this.refreshTopics = refreshTopics;
        this.practice = practice;
        this.courseActivity = courseActivity;
        this.paywall = paywall;
    }

    public Context authorize(UUID userId, UUID lessonId) {
        return authorize(userId, curriculumContent.getLesson(lessonId));
    }

    public Context authorize(UUID userId, Lesson lesson) {
        return authorize(userId, lesson, false);
    }

    /**
     * Everything the gate needs from Content, read before the caller takes the learner lock and opens its transaction:
     * the lesson, the ordered lessons of its topic, the topic's Practice sets (only when an earlier lesson exists), the
     * free course ids, and the topic order when the topic is not yet in the learner's curriculum.
     */
    public record Remote(Lesson lesson, List<LessonSummary> summaries,
                         LearningContentClient.TopicPracticeSets practice, Set<UUID> freeCourses,
                         List<LearningContentClient.Topic> sequence) {}

    public Remote load(UUID userId, UUID lessonId) {
        return load(userId, curriculumContent.getLesson(lessonId));
    }

    public Remote load(UUID userId, Lesson lesson) {
        var summaries = orderedLessons(curriculumContent.getTopicLessons(lesson.topicId()));
        boolean hasEarlierLesson = !summaries.isEmpty() && !summaries.getFirst().lessonId().equals(lesson.lessonId())
                && summaries.stream().anyMatch(summary -> summary.lessonId().equals(lesson.lessonId()));
        var practiceCatalog = hasEarlierLesson ? practiceContent.topicPracticeSets(lesson.topicId()) : null;
        Set<UUID> freeCourses = lesson.courseId() == null ? Set.of() : curriculumContent.getFreeCourseIds();
        return new Remote(lesson, summaries, practiceCatalog, freeCourses, sequenceForTopic(userId, lesson.topicId()));
    }

    /** The topic order, read before the lock, when the topic is not yet in the learner's curriculum; otherwise null. */
    public List<LearningContentClient.Topic> sequenceForTopic(UUID userId, UUID topicId) {
        var known = curricula.find(userId).topic(topicId);
        return known.isEmpty() || known.get().skills().isEmpty() ? refreshTopics.fetchSequence() : null;
    }

    /** The gate with its Content facts already read; the caller holds the learner's lock. */
    public Context authorize(UUID userId, Remote remote) {
        return authorize(userId, remote, false, false, true);
    }

    /**
     * The gate for reading. A pending review does not shut a lesson the learner has completed, or the lesson that owns
     * the review: they stay readable (slides, summary, documents) so the learner can go back over it while doing the
     * review. The review still blocks submitting work and opening a lesson not yet reached.
     */
    public Context authorizeToRead(UUID userId, UUID lessonId) {
        return authorizeToRead(userId, curriculumContent.getLesson(lessonId));
    }

    public Context authorizeToRead(UUID userId, Lesson lesson) {
        return authorize(userId, lesson, true, false);
    }

    /** Checks lesson access using the catalog summary before the full lesson payload, including audio URLs, is read. */
    public Context authorizeToRead(UUID userId, LessonSummary summary) {
        return authorize(userId, lessonOf(summary), true, false);
    }

    private static Lesson lessonOf(LessonSummary summary) {
        return new Lesson(summary.lessonId(), summary.topicId(), summary.code(), summary.title(),
                summary.summary(), summary.sortOrder(), summary.knowledgePointIds(), List.of(), summary.skill(),
                summary.skills(), summary.courseId(), summary.skillPosition());
    }

    /**
     * For reading: the catalog summary (not the full payload with audio URLs) and the Content facts the gate needs, read
     * before the caller opens a transaction.
     */
    public Remote loadForReading(UUID userId, UUID lessonId) {
        return load(userId, lessonOf(curriculumContent.getLessonAccessSummary(lessonId)));
    }

    /** The reading gate with its Content facts already read. */
    public Context authorizeToRead(UUID userId, Remote remote) {
        return authorize(userId, remote, true, false, true);
    }

    public ReadContext authorizeAndLoadForReading(UUID userId, UUID lessonId) {
        Context context = authorizeToRead(userId, curriculumContent.getLessonAccessSummary(lessonId));
        return new ReadContext(context, curriculumContent.getLesson(lessonId, true));
    }

    /** Completed lesson practice and review catalogs stay available after Premium expires. */
    public Context authorizePracticeSets(UUID userId, UUID lessonId) {
        return authorize(userId, curriculumContent.getLesson(lessonId), true, true, false);
    }

    private Context authorize(UUID userId, Lesson lesson, boolean reading) {
        return authorize(userId, lesson, reading, false);
    }

    private Context authorize(UUID userId, Lesson lesson, boolean reading, boolean allowCompletedPaywall) {
        return authorize(userId, lesson, reading, allowCompletedPaywall, true);
    }

    private Context authorize(UUID userId, Lesson lesson, boolean reading, boolean allowCompletedPaywall,
                              boolean persistPracticePasses) {
        return authorize(userId, load(userId, lesson), reading, allowCompletedPaywall, persistPracticePasses);
    }

    private Context authorize(UUID userId, Remote remote, boolean reading, boolean allowCompletedPaywall,
                              boolean persistPracticePasses) {
        Lesson lesson = remote.lesson();
        var paywallRequest = paywall.forLearner(userId, remote.freeCourses());
        var summaries = remote.summaries();
        var progress = lessons.findByTopic(userId, lesson.topicId());
        boolean previousComplete = true;
        boolean found = false;
        Set<LearningSkill> lessonSkills = lesson.skills();
        List<UUID> previousIds = new ArrayList<>();
        for (var summary : summaries) {
            if (summary.lessonId().equals(lesson.lessonId())) {
                found = true;
                if (lessonSkills.isEmpty()) lessonSkills = summary.skills();
                break;
            }
            previousComplete &= completed(progress.get(summary.lessonId()));
            previousIds.add(summary.lessonId());
        }
        var currentProgress = progress.get(lesson.lessonId());
        if (currentProgress == null) currentProgress = lessons.find(userId, lesson.lessonId()).orElse(null);
        if (!found) throw new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy bài học.");
        if (!(reading && allowCompletedPaywall && completed(currentProgress))) {
            paywallRequest.requireLessonOpen(lesson, currentProgress, lessonSkills);
        }
        var topic = topic(userId, lesson.topicId(), remote.sequence());
        List<UUID> needPractice = found && previousComplete
                ? lessonsNeedingPractice(userId, lesson.topicId(), previousIds, progress, persistPracticePasses,
                        remote.practice())
                : List.of();
        Set<UUID> previous = Set.copyOf(previousIds);
        var pending = reviews.findPending(userId);
        if (reading && (completed(progress.get(lesson.lessonId()))
                || pending.stream().anyMatch(review -> lesson.lessonId().equals(review.lessonId())))) {
            pending = List.of();
        }
        gate.authorize(pending, null, skillsOf(lesson, topic), previous,
                status(userId, lesson.topicId()), previousComplete, needPractice);
        return new Context(lesson, currentProgress, previousComplete, previous, needPractice, paywallRequest,
                lessonSkills);
    }

    /**
     * The earlier lessons whose Practice is not passed, in lesson order. A lesson with no Practice counts as passed. A
     * pass found here is stored, so a lesson that opened is not locked again when Content later publishes more sets.
     * The first lesson of a topic has no earlier lesson, so Content is not asked for Practice at all.
     */
    private List<UUID> lessonsNeedingPractice(UUID userId, UUID topicId, List<UUID> previousIds,
                                              Map<UUID, LessonProgress> progress, boolean persistPracticePasses,
                                              LearningContentClient.TopicPracticeSets catalog) {
        if (previousIds.isEmpty()) return List.of();
        Map<UUID, Boolean> completedByLesson = new LinkedHashMap<>();
        for (UUID id : previousIds) completedByLesson.put(id, completed(progress.get(id)));
        var states = (catalog != null ? practice.forTopic(userId, topicId, completedByLesson, catalog)
                : practice.forTopic(userId, topicId, completedByLesson)).clearances();
        if (persistPracticePasses) practice.persistPassed(userId, states);
        return previousIds.stream().filter(id -> states.get(id).status() != PracticeStatus.PASSED).toList();
    }

    /** Checks the gate again after a curriculum refresh may have changed the learner's current topic. */
    public void reauthorize(UUID userId, Context context) {
        context.paywallRequest().requireLessonOpen(context.lesson(), context.progress(),
                context.skills());
        var topic = topic(userId, context.lesson().topicId());
        gate.authorize(reviews.findPending(userId), null, skillsOf(context.lesson(), topic),
                context.previousLessonIds(), status(userId, context.lesson().topicId()),
                context.previousLessonsComplete(), context.lessonsNeedingPractice());
    }

    public TopicProgress topic(UUID userId, UUID topicId) {
        return topic(userId, topicId, null);
    }

    /** {@code sequence} is the topic order read beforehand; when it is null the order is read here if needed. */
    public TopicProgress topic(UUID userId, UUID topicId, List<LearningContentClient.Topic> sequence) {
        var found = curricula.find(userId).topic(topicId);
        if (found.isEmpty() || found.get().skills().isEmpty()) {
            refresh(userId, sequence);
            found = curricula.find(userId).topic(topicId);
        }
        return found.orElse(new TopicProgress(topicId, null, null));
    }

    private void refresh(UUID userId, List<LearningContentClient.Topic> sequence) {
        if (sequence != null) refreshTopics.apply(userId, sequence); else refreshTopics.execute(userId);
    }

    /** The skills the lesson teaches; a lesson Content sent without them takes its topic's skills. */
    public static Set<LearningSkill> skillsOf(Lesson lesson, TopicProgress topic) {
        return lesson.skills().isEmpty() ? topic.skills() : lesson.skills();
    }

    public TopicStatus status(UUID userId, UUID topicId) {
        return curricula.find(userId).status(topicId);
    }

    /**
     * The learner's progress in the lesson, placed where Content currently has it and saved; created on first use.
     */
    public LessonProgress refresh(UUID userId, Lesson lesson, LessonProgress current) {
        courseActivity.record(userId, lesson.topicId());
        LessonProgress progress = current != null ? current
                : lessons.find(userId, lesson.lessonId()).orElseGet(() -> LessonProgress.start(userId,
                lesson.lessonId(), lesson.topicId(), lesson.sortOrder(), lesson.knowledgePointIds()));
        progress.place(lesson.topicId(), lesson.sortOrder(), lesson.knowledgePointIds());
        lessons.save(progress);
        return progress;
    }

    /** Knowledge points in the learner's catalog, refreshing the curriculum once when {@code needed} are missing. */
    public Set<UUID> knownKnowledgePoints(UUID userId, Collection<UUID> needed) {
        return knownKnowledgePoints(userId, needed, null);
    }

    /** As above with the topic order read beforehand (see {@link #sequenceForKnowledgePoints}); null reads it here. */
    public Set<UUID> knownKnowledgePoints(UUID userId, Collection<UUID> needed,
                                          List<LearningContentClient.Topic> sequence) {
        Set<UUID> known = catalog(userId);
        if (!known.containsAll(needed)) {
            refresh(userId, sequence);
            known = catalog(userId);
        }
        return known;
    }

    /** The topic order, read before the lock, when the learner's catalog lacks some of {@code needed}; otherwise null. */
    public List<LearningContentClient.Topic> sequenceForKnowledgePoints(UUID userId, Collection<UUID> needed) {
        return catalog(userId).containsAll(needed) ? null : refreshTopics.fetchSequence();
    }

    private Set<UUID> catalog(UUID userId) {
        return evidence.findMasteryHistories(userId).stream().map(MasteryHistory::knowledgePointId)
                .collect(Collectors.toSet());
    }

    public static boolean completed(LessonProgress progress) {
        return progress != null && progress.isCompleted();
    }

    public static List<LessonSummary> orderedLessons(List<LessonSummary> lessons) {
        return lessons.stream().sorted(Comparator.comparingInt(LessonSummary::sortOrder)
                .thenComparing(lesson -> lesson.lessonId().toString())).toList();
    }

    /**
     * {@code previousLessonIds} are the lessons before this one in the topic; {@code lessonsNeedingPractice} are the
     * ones among them whose Practice was not passed when the lesson was opened.
     */
    public record Context(Lesson lesson, LessonProgress progress, boolean previousLessonsComplete,
                          Set<UUID> previousLessonIds, List<UUID> lessonsNeedingPractice,
                          PaywallGate.Request paywallRequest, Set<LearningSkill> skills) {
        public Context(Lesson lesson, LessonProgress progress, boolean previousLessonsComplete,
                       Set<UUID> previousLessonIds, List<UUID> lessonsNeedingPractice) {
            this(lesson, progress, previousLessonsComplete, previousLessonIds, lessonsNeedingPractice, null,
                    lesson.skills());
        }
        public Context(Lesson lesson, LessonProgress progress, boolean previousLessonsComplete,
                       Set<UUID> previousLessonIds, List<UUID> lessonsNeedingPractice,
                       PaywallGate.Request paywallRequest) {
            this(lesson, progress, previousLessonsComplete, previousLessonIds, lessonsNeedingPractice,
                    paywallRequest, lesson.skills());
        }
    }

    public record ReadContext(Context access, Lesson lesson) {}
}
