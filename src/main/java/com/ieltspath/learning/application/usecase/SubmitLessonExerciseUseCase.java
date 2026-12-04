package com.ieltspath.learning.application.usecase;

import com.ieltspath.learning.domain.vo.ErrorTraps;
import com.ieltspath.learning.application.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.exception.LearningRequestException;
import com.ieltspath.learning.application.port.ExerciseSubmissionLog;
import com.ieltspath.learning.application.port.LearnerLock;
import com.ieltspath.learning.application.port.LearningContentClient.Block;
import com.ieltspath.learning.application.port.LearningContentClient.Lesson;
import com.ieltspath.learning.application.port.LearningContentClient.Question;
import com.ieltspath.learning.application.result.SubmissionResult;
import com.ieltspath.learning.application.service.AnswerSheet;
import com.ieltspath.learning.application.service.GamificationRecorder;
import com.ieltspath.learning.application.service.HeartsService;
import com.ieltspath.learning.application.service.LessonAccess;
import com.ieltspath.learning.application.service.LessonEvidenceReference;
import com.ieltspath.learning.application.service.LessonViewAssembler;
import com.ieltspath.learning.application.service.PracticeProgress;
import com.ieltspath.learning.application.service.TopicCompletion;
import com.ieltspath.learning.domain.aggregate.LessonProgress;
import com.ieltspath.learning.domain.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.application.service.QuestionEvents;
import com.ieltspath.learning.application.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.service.ErrorTrapEvidence;
import com.ieltspath.learning.application.service.ErrorTrapCatalog;
import com.ieltspath.learning.application.service.AnswerDurations;
import com.ieltspath.learning.domain.service.ErrorTagger;
import com.ieltspath.learning.domain.vo.QuestionAttemptEvent;
import com.ieltspath.learning.domain.vo.QuestionEventSource;
import com.ieltspath.learning.domain.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.service.AnswerSpecGrader;
import com.ieltspath.learning.domain.service.PassMark;
import com.ieltspath.learning.domain.vo.EvidenceSource;
import com.ieltspath.learning.domain.vo.GamificationSummary;
import com.ieltspath.learning.domain.vo.KnowledgeEvidence;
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
    private final TopicCompletion topicCompletion;
    private final LessonViewAssembler view;
    private final QuestionEvents questionEvents;
    private final MasteryProfileUpdater masteryProfiles;
    private final GamificationRecorder gamificationRecorder;
    private final TransactionTemplate transaction;
    private final HeartsService hearts;
    private final ErrorTrapEvidence errorTrapEvidence;
    private final AnswerSpecGrader grader = new AnswerSpecGrader();
    private final ErrorTagger errorTagger = new ErrorTagger();
    private final Clock clock = Clock.systemUTC();

    public SubmitLessonExerciseUseCase(LearnerLock lock, LessonAccess access, ExerciseSubmissionLog submissions,
                                       KnowledgeEvidenceRepository evidence, LessonProgressRepository lessons,
                                       PracticeProgress practice, LessonViewAssembler view,
                                       TopicCompletion topicCompletion, QuestionEvents questionEvents,
                                       MasteryProfileUpdater masteryProfiles, GamificationRecorder gamificationRecorder,
                                       HeartsService hearts, ErrorTrapEvidence errorTrapEvidence,
            PlatformTransactionManager transactionManager) {
        this.transaction = new TransactionTemplate(transactionManager);
        this.lock = lock;
        this.access = access;
        this.submissions = submissions;
        this.evidence = evidence;
        this.lessons = lessons;
        this.practice = practice;
        this.view = view;
        this.topicCompletion = topicCompletion;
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
        return transaction.execute(status -> executeLocked(userId, lessonId, blockId, command, heartsMax, remote,
                topicOrder));
    }

    private SubmissionResult replay(ExerciseSubmissionLog.Stored submission, UUID userId, UUID lessonId, UUID blockId) {
        if (!submission.userId().equals(userId) || !submission.lessonId().equals(lessonId)
                || !submission.blockId().equals(blockId)) throw requestConflict();
        return submission.response();
    }

    private SubmissionResult executeLocked(UUID userId, UUID lessonId, UUID blockId, SubmitExerciseCommand command,
                                           int heartsMax, LessonAccess.Remote remote,
                                           java.util.List<com.ieltspath.learning.application.port.LearningContentClient.Topic> topicOrder) {
        lock.lock(userId);
        var saved = submissions.find(command.requestId());
        if (saved.isPresent()) return replay(saved.get(), userId, lessonId, blockId);
        hearts.requireHearts(userId, heartsMax);
        LessonAccess.Context context = access.authorize(userId, remote);
        Lesson lesson = context.lesson();
        Block block = lesson.blocks().stream().filter(item -> item.blockId().equals(blockId)
                        && "EXERCISE".equals(item.blockType())).findFirst()
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy khối bài tập."));
        if (block.isEssay()) {
            throw new LearningRequestException(409, "ESSAY_BLOCK", "Khối bài viết luận cần được nộp tại mục nộp bài viết.");
        }
        List<Question> questions = LessonViewAssembler.orderedQuestions(block);
        Map<UUID, Object> answers = AnswerSheet.require(
                questions.stream().map(Question::questionVersionId).toList(), command.answers());
        Set<UUID> opened = new HashSet<>(submissions.wrongQuestions(userId, lessonId)
                .getOrDefault(blockId, Set.of()));
        List<AnswerSpecGrader.Grade> grades = questions.stream()
                .map(question -> grader.grade(question.answerSpec(), answers.get(question.questionVersionId()))).toList();
        if (grades.stream().anyMatch(grade -> !grade.gradable())) {
            throw new LearningRequestException(422, "UNGRADABLE_EXERCISE", "Bài tập chứa dạng câu hỏi chưa được hỗ trợ.");
        }
        boolean firstSubmission = !submissions.exists(userId, lessonId, blockId);
        // Every submission is logged per question; only the first one also becomes mastery evidence below.
        Map<UUID, Long> durations = AnswerDurations.of(command.answers());
        List<QuestionAttemptEvent> events = new ArrayList<>();
        List<String> resultErrorCodes = new ArrayList<>();
        for (int index = 0; index < questions.size(); index++) {
            Question question = questions.get(index);
            UUID questionId = question.questionVersionId();
            boolean correct = grades.get(index).correct();
            String errorCode = correct ? null : errorTagger.tag(question.answerSpec(), answers.get(questionId), false);
            resultErrorCodes.add(errorCode);
            events.add(QuestionAttemptEvent.of(userId, questionId, List.copyOf(new LinkedHashSet<>(question.knowledgePointIds())),
                    correct, durations.get(questionId), errorCode, QuestionEventSource.LESSON_EXERCISE,
                    command.requestId(), firstSubmission));
        }
        questionEvents.record(events);
        Set<UUID> knownKps = firstSubmission ? access.knownKnowledgePoints(userId, exerciseKnowledgePoints(lesson), topicOrder)
                : Set.of();
        // Refresh may change the first unpassed topic; authorize again before changing progress.
        if (firstSubmission) access.reauthorize(userId, context);
        LessonProgress progress = access.refresh(userId, lesson, context.progress());
        boolean blockPassed = PassMark.passes(
                grades.stream().filter(AnswerSpecGrader.Grade::correct).count(), questions.size());
        if (blockPassed) progress.passBlock(blockId);
        Set<UUID> passed = new HashSet<>(progress.passedBlockIds());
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
            evidence.append(userId, firstAnswers);
            masteryProfiles.recordEvidence(userId, firstAnswers, withoutMilestone);
            errorTrapEvidence.createReviews(userId, lessonId, firstAnswers);
        }
        Map<String, com.ieltspath.learning.application.service.ErrorTypeTexts.Text> errorTexts =
                errorTrapEvidence.errorTexts(resultErrorCodes);
        // Essay blocks never gate completion: a learner without points can still finish every lesson.
        boolean lessonCompleted = LessonAccess.completed(context.progress()) || lesson.blocks().stream()
                .filter(Block::isExercise).allMatch(item -> passed.contains(item.blockId()));
        List<SubmissionResult.AnswerResult> results = new ArrayList<>();
        for (int index = 0; index < questions.size(); index++) {
            var question = questions.get(index);
            var grade = grades.get(index);
            if (!grade.correct()) opened.add(question.questionVersionId());
            results.add(new SubmissionResult.AnswerResult(question.questionVersionId(), grade.correct(),
                    blockPassed ? grade.correctAnswer() : null, blockPassed ? question.explanation() : null,
                    view.hint(question, passed.contains(blockId), opened),
                    errorTrapEvidence.feedback(resultErrorCodes.get(index), errorTexts)));
        }
        // XP is awarded for the first submission of a block only; a repeat shows the learner's standing unchanged.
        GamificationSummary xp = firstSubmission
                ? gamificationRecorder.recordCorrectAnswers(userId, command.requestId(), correctQuestionIds(questions, grades))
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
            practice.refreshPassForLesson(userId, lesson.lessonId());
            topicCompletion.onLessonCompleted(userId, lesson.topicId());
        }
        return response;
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
