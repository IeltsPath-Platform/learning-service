package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.curriculum.service.LessonCompletion;
import com.ieltspath.learning.application.mastery.service.LessonEvidenceReference;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.mastery.service.QuestionEvents;
import com.ieltspath.learning.application.review.service.CriterionReviewCompletion;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Block;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson;
import com.ieltspath.learning.application.shared.service.RemoteReads;
import com.ieltspath.learning.application.writing.result.WritingSubmissionResult;
import com.ieltspath.learning.application.writing.service.EssayPrompts;
import com.ieltspath.learning.application.writing.service.EssaySubmissionFlow;
import com.ieltspath.learning.application.writing.service.WritingMasteryCounting;
import com.ieltspath.learning.application.writing.service.WritingSubmissionViewAssembler;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.service.WritingEvidenceRule;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.mastery.vo.QuestionAttemptEvent;
import com.ieltspath.learning.domain.mastery.vo.QuestionEventSource;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.CountedPrompt;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.FailedWritingCriterion;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Takes a lesson essay for grading. The request: check the text → look up {@code requestId} → load the lesson → check
 * the word range of its prompt → check the balance → [transaction: gate, record GRADING] and answer GRADING. {@code WritingGradingJob} then applies the daily
 * limit and grades with the LLM (no transaction, no lock), storing the grade as PAYMENT_PENDING; {@link #settle} debits
 * (idempotent) and records GRADED with the evidence [transaction], from the job when nothing is owed, otherwise from the
 * learner's next read. A resend with the same {@code requestId} continues from where the last one stopped, so the LLM
 * runs and points are charged at most once per success.
 * {@link WritingSubmission} holds the status rules; writes outside the lock are compare-and-set on the status.
 * Only the first essay graded on a prompt is evidence ({@link WritingMasteryCounting}); a revision or any later essay on
 * the same prompt is graded and commented but moves no mastery.
 */
@Service
public class SubmitLessonEssayUseCase {
    private static final Logger log = LoggerFactory.getLogger(SubmitLessonEssayUseCase.class);

    private final CurriculumContent content;
    private final LessonAccess access;
    private final LearnerLock lock;
    private final KnowledgeEvidenceRepository evidence;
    private final WritingSubmissionRepository essays;
    private final EssaySubmissionFlow flow;
    private final TransactionTemplate transaction;
    private final WritingSubmissionViewAssembler view;
    private final QuestionEvents questionEvents;
    private final MasteryProfileUpdater masteryProfiles;
    private final CriterionReviewCompletion criterionCompletion;
    private final WritingMasteryCounting counting;
    private final LessonCompletion lessonCompletion;
    private final WritingEvidenceRule writingEvidence = new WritingEvidenceRule();
    private final Clock clock = Clock.systemUTC();

    public SubmitLessonEssayUseCase(CurriculumContent content, LessonAccess access, LearnerLock lock,
                                    KnowledgeEvidenceRepository evidence, WritingSubmissionRepository essays,
                                    EssaySubmissionFlow flow, PlatformTransactionManager transactionManager,
                                    WritingSubmissionViewAssembler view, QuestionEvents questionEvents,
                                    MasteryProfileUpdater masteryProfiles, CriterionReviewCompletion criterionCompletion,
                                    WritingMasteryCounting counting, LessonCompletion lessonCompletion) {
        this.lessonCompletion = lessonCompletion;
        this.counting = counting;
        this.questionEvents = questionEvents;
        this.masteryProfiles = masteryProfiles;
        this.criterionCompletion = criterionCompletion;
        this.content = content;
        this.access = access;
        this.lock = lock;
        this.evidence = evidence;
        this.essays = essays;
        this.flow = flow;
        this.transaction = new TransactionTemplate(transactionManager);
        this.view = view;
    }

    public WritingSubmissionResult execute(UUID userId, UUID lessonId, UUID blockId, UUID requestId, String essayText) {
        return execute(userId, lessonId, blockId, requestId, essayText, null);
    }

    /**
     * As above; with {@code revising} the new essay is stored as the next revision of that graded essay, and only when
     * nothing else has revised it yet (checked under the learner lock, so a chain never branches).
     */
    public WritingSubmissionResult execute(UUID userId, UUID lessonId, UUID blockId, UUID requestId, String essayText,
                                           WritingSubmission revising) {
        // The word range depends on the prompt, which is only known once the lesson is read: here only what every
        // prompt needs is checked, and the range is checked as soon as the prompt is known.
        flow.requireText(essayText);

        Optional<WritingSubmission> existing = essays.findByRequestId(requestId);
        if (existing.isPresent()) {
            WritingSubmission submission = existing.get();
            if (!submission.userId().equals(userId) || !lessonId.equals(submission.lessonId())
                    || !blockId.equals(submission.blockId())) throw EssaySubmissionFlow.requestConflict();
            if (submission.status() == WritingSubmissionStatus.GRADED
                    || submission.status() == WritingSubmissionStatus.GRADING) return view.assemble(submission);
            if (submission.status() == WritingSubmissionStatus.PAYMENT_PENDING) return settle(submission);
        }
        boolean premium = flow.premiumLearner();
        boolean unavailable = flow.graderUnavailable();

        Lesson lesson = content.getLesson(lessonId);
        Block block = lesson.blocks().stream()
                .filter(item -> item.blockId().equals(blockId) && "EXERCISE".equals(item.blockType()))
                .findFirst()
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy khối bài viết."));
        if (!block.isEssay()) {
            throw new LearningRequestException(409, "NOT_ESSAY_BLOCK", "Khối nội dung này không phải là bài viết luận.");
        }
        // An essay is stored only for a prompt that names its question, so what counts is never decided on a guess.
        EssayPrompt prompt = EssayPrompts.countable(EssayPrompts.of(block.questions().getFirst()));
        int words = flow.validate(prompt, essayText);
        if (!unavailable) flow.requireBalance(premium);

        LessonAccess.Remote remote = access.load(userId, lesson);
        WritingSubmission grading = transaction.execute(status -> {
            WritingSubmission saved = startGrading(userId, remote, block, prompt, requestId,
                essayText, words, revising, premium);
            if (unavailable) flow.preserveUnavailable(saved, true);
            return saved;
        });
        if (unavailable) throw EssaySubmissionFlow.gradingUnavailable(grading.id());
        return view.assemble(grading);
    }

    /** Debits a graded essay once and records it GRADED with its evidence; nothing is debited when it costs nothing. */
    public WritingSubmissionResult settle(WritingSubmission submission) {
        Finished[] finished = new Finished[1];
        WritingSubmissionResult result = flow.charge(submission,
                "lesson-writing:" + submission.userId() + ":" + submission.requestId(), "Lesson essay grading",
                (charged, ledgerEntryId) -> {
                    finished[0] = RemoteReads.run(transaction, seeded(charged),
                            reads -> finish(charged, ledgerEntryId, reads));
                    return finished[0].result();
                });
        // Optional criterion reviews ask Content which sets are unseen, so they are made once the grade has committed.
        if (finished[0] != null) {
            criterionCompletion.run(finished[0].userId(), finished[0].lessonId(), finished[0].failedWriting(), List.of());
        }
        return result;
    }

    /** The result, and the weak criteria whose optional reviews are created after the transaction has committed. */
    private record Finished(WritingSubmissionResult result, UUID userId, UUID lessonId,
                            List<FailedWritingCriterion> failedWriting) {
    }

    /**
     * What the transaction would otherwise ask Content for, read before it opens: what finishing the lesson needs (the
     * lesson, its topic's lessons, its Practice sets) while the block is not yet recorded as done, and the topic order the
     * learner's catalog may need when this grade will count as evidence. The Premium job settles through here too.
     */
    private RemoteReads seeded(WritingSubmission charged) {
        RemoteReads reads = new RemoteReads();
        if (charged.status() == WritingSubmissionStatus.GRADED) return reads;
        if (charged.blockId() != null) {
            reads.with(completionKey(charged), lessonCompletion.readToRecord(charged.userId(), charged.lessonId(),
                    charged.blockId()));
        }
        // A prompt that already counts (or has no question id) writes no evidence, so the order is not needed.
        UUID questionId = charged.prompt().questionId();
        if (questionId == null || counting.countedOf(charged.userId(), questionId).isPresent()) return reads;
        List<UUID> kpIds = evidenceKnowledgePoints(charged);
        return reads.with(RemoteReads.key("knowledgePointSequence", charged.id()),
                access.sequenceForKnowledgePoints(charged.userId(), kpIds));
    }

    private static String completionKey(WritingSubmission submission) {
        return RemoteReads.key("lessonCompletion", submission.id());
    }

    private List<UUID> evidenceKnowledgePoints(WritingSubmission submission) {
        List<UUID> questionKps = List.copyOf(new LinkedHashSet<>(submission.prompt().knowledgePointIds()));
        var outcome = writingEvidence.derive(questionKps, submission.prompt().passBand(),
                Boolean.TRUE.equals(submission.passed()), submission.grade());
        return new ArrayList<>(outcome.correctByKnowledgePoint().keySet());
    }

    private WritingSubmission startGrading(UUID userId, LessonAccess.Remote remote, Block block, EssayPrompt prompt,
                                           UUID requestId, String essayText, int words, WritingSubmission revising,
                                           boolean premium) {
        lock.lock(userId);
        Lesson lesson = remote.lesson();
        var context = access.authorize(userId, remote);
        access.refresh(userId, lesson, context.progress());
        Instant now = clock.instant();
        boolean gradingInProgress = false;
        for (WritingSubmission grading : essays.findGrading(userId, block.blockId())) {
            // A grading that outlived its request (for example a crash) no longer blocks the block.
            if (grading.isStale(now.minusSeconds(flow.staleGradingSeconds()))) {
                grading.abandon();
                if (!essays.save(grading)) gradingInProgress = true;
            } else {
                gradingInProgress = true;
            }
        }
        if (gradingInProgress) throw EssaySubmissionFlow.gradingInProgress();
        Optional<WritingSubmission> existing = essays.findByRequestId(requestId);
        if (existing.isEmpty()) {
            // A graded essay still waiting for its debit may already have been charged: a second one would be paid again.
            essays.findPaymentPending(userId, block.blockId()).ifPresent(unpaid -> {
                throw new LearningRequestException(409, "ESSAY_PAYMENT_PENDING",
                        "Bài trước của đề này đã chấm xong và đang chờ trừ điểm. Hãy xem kết quả bài đó trước.",
                        unpaid.id());
            });
            WritingSubmission submission = WritingSubmission.start(UUID.randomUUID(), userId, lesson.lessonId(),
                    block.blockId(), requestId, essayText, words, prompt, flow.pointCost(premium), now);
            if (revising != null) {
                if (essays.hasActiveRevision(revising.id())) {
                    throw new LearningRequestException(409, "REVISION_NOT_LATEST",
                            "Bài viết này đã có bản chỉnh sửa mới hơn; vui lòng sửa trên bản mới nhất.");
                }
                submission.revising(revising.id(), revising.revisionNo() + 1);
            }
            essays.save(submission);
            return submission;
        }
        // Only a FAILED submission is graded again (on the essay it was first sent with); anything else raced ahead.
        WritingSubmission submission = existing.get();
        if (submission.status() != WritingSubmissionStatus.FAILED) throw EssaySubmissionFlow.gradingInProgress();
        submission.restart(now);
        if (!essays.save(submission)) throw EssaySubmissionFlow.gradingInProgress();
        return submission;
    }

    /** Learner lock before the row lock, the same order as every other learner write. */
    private Finished finish(WritingSubmission charged, UUID ledgerEntryId, RemoteReads reads) {
        lock.lock(charged.userId());
        WritingSubmission submission = essays.findForUpdate(charged.id()).orElseThrow();
        if (submission.status() == WritingSubmissionStatus.GRADED) {
            return new Finished(view.assemble(submission), submission.userId(), submission.lessonId(), List.of());
        }
        // Only the first essay graded on a prompt is new writing and so evidence; a revision or a later essay is not.
        boolean firstAttempt = counting.claim(submission.userId(), submission.prompt().questionId(),
                CountedPrompt.Source.LESSON, submission.id());
        boolean passed = Boolean.TRUE.equals(submission.passed());
        List<UUID> questionKps = List.copyOf(new LinkedHashSet<>(submission.prompt().knowledgePointIds()));
        var outcome = writingEvidence.derive(questionKps, submission.prompt().passBand(), passed, submission.grade());
        // Each essay is one event for its prompt; one that does not count is logged with first_submission=false.
        questionEvents.record(List.of(QuestionAttemptEvent.of(submission.userId(), submission.prompt().questionVersionId(),
                questionKps, passed, null, outcome.dominantErrorCode(), QuestionEventSource.LESSON_WRITING,
                submission.id(), firstAttempt)));
        List<FailedWritingCriterion> failedCriteria = List.of();
        if (firstAttempt) {
            List<UUID> kpIds = new ArrayList<>(outcome.correctByKnowledgePoint().keySet());
            Set<UUID> known = access.knownKnowledgePoints(submission.userId(), kpIds,
                    reads.get(RemoteReads.key("knowledgePointSequence", submission.id()),
                            () -> access.sequenceForKnowledgePoints(submission.userId(), kpIds)));
            List<KnowledgeEvidence> essayEvidence = new ArrayList<>();
            for (UUID kpId : kpIds) {
                if (known.contains(kpId)) {
                    essayEvidence.add(KnowledgeEvidence.of(kpId, outcome.correctByKnowledgePoint().get(kpId),
                            EvidenceSource.LESSON_WRITING, LessonEvidenceReference.forWriting(submission.id(), kpId))
                            .forQuestion(submission.prompt().questionVersionId()));
                } else {
                    log.warn("Unknown writing evidence KP: userId={}, submissionId={}, kpId={}",
                            submission.userId(), submission.id(), kpId);
                }
            }
            // An essay that wrote no evidence (its prompt has no point the learner knows) must not keep the prompt.
            if (essayEvidence.isEmpty()) counting.release(submission.userId(), submission.id());
            evidence.append(submission.userId(), essayEvidence);
            masteryProfiles.recordEvidence(submission.userId(), essayEvidence, outcome.criterionKnowledgePoints());
            if (submission.previousSubmissionId() == null) {
                failedCriteria = outcome.failedCriteria().stream()
                        .filter(criterion -> known.contains(criterion.knowledgePointId()))
                        .map(criterion -> criterion.fromSubmission(submission.id())).toList();
            }
        }
        submission.markGraded(ledgerEntryId);
        essays.save(submission);
        // A graded essay, passed or not, is what finishes the block; the lesson completes when nothing else is missing.
        if (submission.blockId() != null) {
            Optional<LessonCompletion.Facts> facts = reads.get(completionKey(submission),
                    () -> lessonCompletion.readToRecord(submission.userId(), submission.lessonId(), submission.blockId()));
            facts.ifPresent(read -> lessonCompletion.recordWriting(submission.userId(), read, submission.blockId()));
        }
        return new Finished(view.assemble(submission), submission.userId(), submission.lessonId(), failedCriteria);
    }
}
