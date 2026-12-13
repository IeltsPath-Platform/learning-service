package com.ieltspath.learning.application.curriculum.usecase;

import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.curriculum.port.ExerciseSubmissionLog;
import com.ieltspath.learning.application.curriculum.result.SubmissionResult;
import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.curriculum.service.LessonCompletion;
import com.ieltspath.learning.application.curriculum.service.LessonViewAssembler;
import com.ieltspath.learning.application.gamification.service.GamificationRecorder;
import com.ieltspath.learning.application.gamification.service.HeartsService;
import com.ieltspath.learning.application.mastery.service.ErrorTrapCatalog;
import com.ieltspath.learning.application.mastery.service.ErrorTrapEvidence;
import com.ieltspath.learning.application.mastery.service.LessonEvidenceReference;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.mastery.service.QuestionEvents;
import com.ieltspath.learning.application.mastery.service.WritingObjectiveFilter;
import com.ieltspath.learning.application.practice.service.AnswerDurations;
import com.ieltspath.learning.application.practice.service.AnswerSheet;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.review.service.ErrorTrapReviews;
import com.ieltspath.learning.application.review.service.ErrorTypeTexts;
import com.ieltspath.learning.application.review.service.TrapReviewCompletion;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Block;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson;
import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonPracticeSet;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Question;
import com.ieltspath.learning.application.shared.service.Prefetched;
import com.ieltspath.learning.domain.curriculum.aggregate.LessonProgress;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.gamification.vo.GamificationSummary;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.service.ErrorTagger;
import com.ieltspath.learning.domain.mastery.vo.ErrorTraps;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.mastery.vo.QuestionAttemptEvent;
import com.ieltspath.learning.domain.mastery.vo.QuestionEventSource;
import com.ieltspath.learning.domain.practice.service.AnswerSpecGrader;
import com.ieltspath.learning.domain.practice.service.PassMark;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Grades one exercise block. A {@code requestId} replays its saved response. Only the first submission of a block is
 * mastery evidence; a passed block reveals its solutions.
 */
@Service
public class SubmitLessonExerciseUseCase {
    private static final Logger log = LoggerFactory.getLogger(SubmitLessonExerciseUseCase.class);

    private final LearnerLock lock;
    private final LessonAccess access;
    private final ExerciseSubmissionLog submissions;
    private final KnowledgeEvidenceRepository evidence;
    private final LessonProgressRepository lessons;
    private final PracticeProgress practice;
    private final LessonCompletion completion;
    private final LessonViewAssembler view;
    private final QuestionEvents questionEvents;
    private final MasteryProfileUpdater masteryProfiles;
    private final GamificationRecorder gamificationRecorder;
    private final TransactionTemplate transaction;
    private final HeartsService hearts;
    private final ErrorTrapEvidence errorTrapEvidence;
    private final TrapReviewCompletion trapReviews;
    private final WritingObjectiveFilter writingFilter;
    private final AnswerSpecGrader grader = new AnswerSpecGrader();
    private final ErrorTagger errorTagger = new ErrorTagger();
    private final Clock clock = Clock.systemUTC();

    public SubmitLessonExerciseUseCase(LearnerLock lock, LessonAccess access, ExerciseSubmissionLog submissions,
                                       KnowledgeEvidenceRepository evidence, LessonProgressRepository lessons,
                                       PracticeProgress practice, LessonViewAssembler view,
                                       LessonCompletion completion, QuestionEvents questionEvents,
                                       MasteryProfileUpdater masteryProfiles, GamificationRecorder gamificationRecorder,
                                       HeartsService hearts, ErrorTrapEvidence errorTrapEvidence,
            PlatformTransactionManager transactionManager, TrapReviewCompletion trapReviews,
                                       WritingObjectiveFilter writingFilter) {
        this.writingFilter = writingFilter;
        this.trapReviews = trapReviews;
        this.transaction = new TransactionTemplate(transactionManager);
        this.lock = lock;
        this.access = access;
        this.submissions = submissions;
        this.evidence = evidence;
        this.lessons = lessons;
        this.practice = practice;
        this.view = view;
        this.completion = completion;
        this.questionEvents = questionEvents;
        this.masteryProfiles = masteryProfiles;
        this.gamificationRecorder = gamificationRecorder;
        this.hearts = hearts;
        this.errorTrapEvidence = errorTrapEvidence;
    }

    public SubmissionResult execute(UUID userId, UUID lessonId, UUID blockId, SubmitExerciseCommand command) {
        // A repeat of a request already answered needs neither Access nor Content.
        var replayed = submissions.find(command.requestId());
        if (replayed.isPresent()) return replay(replayed.get(), userId, lessonId, blockId);
        int heartsMax = hearts.planMax(userId); // Access answers before any transaction opens
        LessonAccess.Remote remote = access.load(userId, lessonId); // so does Content
        var topicOrder = remote.sequence() != null ? remote.sequence()
                : access.sequenceForKnowledgePoints(userId, exerciseKnowledgePoints(remote.lesson()));
        Prefetch reads = prefetch(userId, lessonId, blockId, command, remote);
        Outcome outcome = transaction.execute(status -> executeLocked(userId, lessonId, blockId, command, heartsMax,
                remote, topicOrder, reads));
        trapReviews.run(userId, lessonId, outcome.dueTraps(), null);
        return outcome.response();
    }

    private SubmissionResult replay(ExerciseSubmissionLog.Stored submission, UUID userId, UUID lessonId, UUID blockId) {
        if (!submission.userId().equals(userId) || !submission.lessonId().equals(lessonId)
                || !submission.blockId().equals(blockId)) throw requestConflict();
        return submission.response();
    }

    /** The block's questions, the learner's answers and how each was graded; pure, so it runs before and inside the transaction. */
    private record Graded(List<Question> questions, Map<UUID, Object> answers, List<AnswerSpecGrader.Grade> grades) {
        boolean blockPassed() {
            return PassMark.passes(grades.stream().filter(AnswerSpecGrader.Grade::correct).count(), questions.size());
        }
    }

    private record Outcome(SubmissionResult response, List<ErrorTrapReviews.DueTrap> dueTraps) { }

    /** What the transaction would otherwise ask other services for, read before it opens. */
    private record Prefetch(Prefetched<Map<String, ErrorTypeTexts.Text>> texts,
                            Prefetched<Map<UUID, String>> difficulties,
                            Prefetched<List<LessonPracticeSet>> practiceSets) {
        static final Prefetch NONE = new Prefetch(Prefetched.none(), Prefetched.none(), Prefetched.none());
    }

    private Graded grade(Lesson lesson, UUID blockId, SubmitExerciseCommand command) {
        Block block = lesson.blocks().stream().filter(item -> item.blockId().equals(blockId)
                        && "EXERCISE".equals(item.blockType())).findFirst()
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy khối bài tập."));
        if (block.isEssay()) {
            throw new LearningRequestException(409, "ESSAY_BLOCK", "Khối bài viết luận cần được nộp tại mục nộp bài viết.");
        }
        List<Question> questions = LessonViewAssembler.orderedQuestions(block);
        Map<UUID, Object> answers = AnswerSheet.require(
                questions.stream().map(Question::questionVersionId).toList(), command.answers());
        List<AnswerSpecGrader.Grade> grades = questions.stream()
                .map(question -> grader.grade(question.answerSpec(), answers.get(question.questionVersionId()))).toList();
        if (grades.stream().anyMatch(grade -> !grade.gradable())) {
            throw new LearningRequestException(422, "UNGRADABLE_EXERCISE", "Bài tập chứa dạng câu hỏi chưa được hỗ trợ.");
        }
        return new Graded(questions, answers, grades);
    }

    private List<String> errorCodes(Graded graded) {
        List<String> codes = new ArrayList<>();
        for (int index = 0; index < graded.questions().size(); index++) {
            Question question = graded.questions().get(index);
            codes.add(graded.grades().get(index).correct() ? null
                    : errorTagger.tag(question.answerSpec(), graded.answers().get(question.questionVersionId()), false));
        }
        return codes;
    }

    /**
     * Reads, before the transaction, what grading the answers will need from other services. Grading is pure, so it is done
     * here to find out; a request that cannot be graded reads nothing and is refused inside the transaction, in its own order.
     */
    private Prefetch prefetch(UUID userId, UUID lessonId, UUID blockId, SubmitExerciseCommand command,
                              LessonAccess.Remote remote) {
        try {
            Graded graded = grade(remote.lesson(), blockId, command);
            List<String> codes = errorCodes(graded);
            Prefetched<Map<String, ErrorTypeTexts.Text>> texts = codes.stream().anyMatch(Objects::nonNull)
                    ? Prefetched.of(() -> errorTrapEvidence.errorTexts(codes)) : Prefetched.none();
            List<UUID> correct = correctQuestionIds(graded.questions(), graded.grades());
            Prefetched<Map<UUID, String>> difficulties =
                    !correct.isEmpty() && !submissions.exists(userId, lessonId, blockId)
                            ? Prefetched.of(() -> gamificationRecorder.difficultiesOf(correct)) : Prefetched.none();
            Prefetched<List<LessonPracticeSet>> sets = graded.blockPassed()
                    && couldCompleteLesson(userId, remote.lesson(), blockId)
                    ? Prefetched.of(() -> practice.lessonSets(lessonId)) : Prefetched.none();
            return new Prefetch(texts, difficulties, sets);
        } catch (RuntimeException refused) {
            return Prefetch.NONE;
        }
    }

    /**
     * Whether passing this block could finish the lesson: it is not completed, every other exercise block is passed and
     * every writing block is done.
     */
    private boolean couldCompleteLesson(UUID userId, Lesson lesson, UUID blockId) {
        LessonProgress progress = lessons.find(userId, lesson.lessonId()).orElse(null);
        if (LessonAccess.completed(progress)) return false;
        Set<UUID> passedBefore = progress == null ? Set.of() : progress.passedBlockIds();
        return lesson.blocks().stream().filter(Block::isExercise).map(Block::blockId)
                .allMatch(id -> id.equals(blockId) || passedBefore.contains(id))
                && completion.writingDone(userId, lesson);
    }

    private Outcome executeLocked(UUID userId, UUID lessonId, UUID blockId, SubmitExerciseCommand command,
                                  int heartsMax, LessonAccess.Remote remote,
                                  java.util.List<com.ieltspath.learning.application.shared.port.LearningContentClient.Topic> topicOrder,
                                  Prefetch reads) {
        lock.lock(userId);
        var saved = submissions.find(command.requestId());
        if (saved.isPresent()) return new Outcome(replay(saved.get(), userId, lessonId, blockId), List.of());
        hearts.requireHearts(userId, heartsMax);
        LessonAccess.Context context = access.authorize(userId, remote);
        Lesson lesson = context.lesson();
        Graded graded = grade(lesson, blockId, command);
        List<Question> questions = graded.questions();
        Map<UUID, Object> answers = graded.answers();
        List<AnswerSpecGrader.Grade> grades = graded.grades();
        Set<UUID> opened = new HashSet<>(submissions.wrongQuestions(userId, lessonId)
                .getOrDefault(blockId, Set.of()));
        boolean firstSubmission = !submissions.exists(userId, lessonId, blockId);
        // Every submission is logged per question; only the first one also becomes mastery evidence below.
        Map<UUID, Long> durations = AnswerDurations.of(command.answers());
        List<QuestionAttemptEvent> events = new ArrayList<>();
        List<String> resultErrorCodes = errorCodes(graded);
        for (int index = 0; index < questions.size(); index++) {
            Question question = questions.get(index);
            UUID questionId = question.questionVersionId();
            boolean correct = grades.get(index).correct();
            events.add(QuestionAttemptEvent.of(userId, questionId, List.copyOf(new LinkedHashSet<>(question.knowledgePointIds())),
                    correct, durations.get(questionId), resultErrorCodes.get(index), QuestionEventSource.LESSON_EXERCISE,
                    command.requestId(), firstSubmission));
        }
        questionEvents.record(events);
        Set<UUID> knownKps = firstSubmission ? access.knownKnowledgePoints(userId, exerciseKnowledgePoints(lesson), topicOrder)
                : Set.of();
        // Refresh may change the first unpassed topic; authorize again before changing progress.
        if (firstSubmission) access.reauthorize(userId, context);
        LessonProgress progress = access.refresh(userId, lesson, context.progress());
        boolean blockPassed = graded.blockPassed();
        if (blockPassed) progress.passBlock(blockId);
        Set<UUID> passed = new HashSet<>(progress.passedBlockIds());
        List<ErrorTrapReviews.DueTrap> dueTraps = List.of();
        if (firstSubmission) {
            List<KnowledgeEvidence> firstAnswers = new ArrayList<>();
            Set<UUID> withoutMilestone = new HashSet<>();
            ErrorTraps trapCatalog = errorTrapEvidence.loadIfNeeded(
                    questions.stream().anyMatch(question -> question.answerSpec().get("distractors") instanceof Map<?, ?>));
            for (int index = 0; index < questions.size(); index++) {
                Question question = questions.get(index);
                for (UUID kpId : new LinkedHashSet<>(question.knowledgePointIds())) {
                    if (knownKps.contains(kpId)) {
                        firstAnswers.add(KnowledgeEvidence.of(kpId, grades.get(index).correct(),
                                EvidenceSource.LESSON_EXERCISE,
                                LessonEvidenceReference.create(command.requestId(), question.questionVersionId(), kpId))
                                .forQuestion(question.questionVersionId()));
                    } else {
                        log.warn("Unknown lesson evidence KP: userId={}, questionVersionId={}, kpId={}",
                                userId, question.questionVersionId(), kpId);
                    }
                }
                errorTrapEvidence.append(firstAnswers, withoutMilestone,
                        question.answerSpec(), grades.get(index).correct(), errorTagger.tag(question.answerSpec(),
                                answers.get(question.questionVersionId()), grades.get(index).correct()),
                        question.questionVersionId(), kp -> LessonEvidenceReference.create(command.requestId(),
                                question.questionVersionId(), kp), trapCatalog);
            }
            // Every answer of a lesson block is objective: a Writing point (not a trap point) is practice, not evidence.
            List<KnowledgeEvidence> counted = writingFilter.keep(firstAnswers);
            evidence.append(userId, counted);
            masteryProfiles.recordEvidence(userId, counted, withoutMilestone);
            dueTraps = errorTrapEvidence.dueReviews(userId, counted);
        }
        Map<String, ErrorTypeTexts.Text> errorTexts = reads.texts().or(() -> errorTrapEvidence.errorTexts(resultErrorCodes));
        // A writing block gates completion too: it must be done (graded, or its examiner review asked for).
        boolean lessonCompleted = LessonAccess.completed(context.progress())
                || completion.requirementsMet(userId, lesson, passed);
        List<SubmissionResult.AnswerResult> results = new ArrayList<>();
        for (int index = 0; index < questions.size(); index++) {
            var question = questions.get(index);
            var grade = grades.get(index);
            if (!grade.correct()) opened.add(question.questionVersionId());
            // Every submission shows which answers were right, with the explanation, passed or not.
            results.add(new SubmissionResult.AnswerResult(question.questionVersionId(), grade.correct(),
                    grade.correctAnswer(), question.explanation(),
                    view.hint(question, passed.contains(blockId), opened),
                    errorTrapEvidence.feedback(resultErrorCodes.get(index), errorTexts)));
        }
        // XP is awarded for the first submission of a block only; a repeat shows the learner's standing unchanged.
        List<UUID> correctIds = correctQuestionIds(questions, grades);
        GamificationSummary xp = firstSubmission
                ? gamificationRecorder.recordCorrectAnswers(userId, command.requestId(), correctIds,
                        () -> reads.difficulties().or(() -> gamificationRecorder.difficultiesOf(correctIds)))
                : gamificationRecorder.current(userId);
        // Every lesson question is objective, so each wrong answer costs one heart; a level-up above has already refilled.
        int wrong = (int) grades.stream().filter(grade -> !grade.correct()).count();
        HeartsService.Snapshot heartState = hearts.lose(userId, wrong);
        GamificationSummary gamification = xp.withHearts(wrong, heartState.hearts(), heartState.nextHeartAt());
        SubmissionResult response = new SubmissionResult(blockPassed, lessonCompleted, List.copyOf(results),
                gamification);
        if (!submissions.save(userId, lessonId, blockId, command, response)) throw requestConflict();
        boolean newlyCompleted = lessonCompleted && progress.complete(clock.instant());
        lessons.save(progress);
        if (newlyCompleted) {
            completion.onCompleted(userId, lesson, remote.summaries(),
                    reads.practiceSets().or(() -> practice.lessonSets(lesson.lessonId())));
        }
        return new Outcome(response, dueTraps);
    }

    private static List<UUID> correctQuestionIds(List<Question> questions, List<AnswerSpecGrader.Grade> grades) {
        List<UUID> correct = new ArrayList<>();
        for (int index = 0; index < questions.size(); index++) {
            if (grades.get(index).correct()) correct.add(questions.get(index).questionVersionId());
        }
        return correct;
    }

    private static Set<UUID> exerciseKnowledgePoints(Lesson lesson) {
        return lesson.blocks().stream().filter(Block::isExercise)
                .flatMap(block -> block.questions().stream()).flatMap(question -> question.knowledgePointIds().stream())
                .collect(Collectors.toSet());
    }

    private static LearningRequestException requestConflict() {
        return new LearningRequestException(409, "REQUEST_CONFLICT", "Mã yêu cầu này đã được sử dụng cho một bài nộp khác.");
    }
}
