package com.ieltspath.learning.application.writing.service;

import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.InsufficientPointsException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LlmUsageQuota;
import com.ieltspath.learning.application.shared.service.GradingServiceSettings;
import com.ieltspath.learning.application.writing.exception.WritingGradingException;
import com.ieltspath.learning.application.writing.result.WritingSubmissionResult;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.service.WritingScore;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.function.BiFunction;

/**
 * The paid essay grading steps shared by lesson and practice essays: validate the text, check the balance, take the
 * daily LLM quota, grade outside any transaction, store the grade as PAYMENT_PENDING, then debit once (idempotent on
 * the ledger key) before the caller records GRADED. Each caller owns its gate, the GRADING row and what GRADED means.
 */
@Component
public class EssaySubmissionFlow {
    public static final String USAGE_KIND = "writing_grading";
    public static final String DAILY_LIMIT_REACHED = "DAILY_LIMIT_REACHED";
    /** A short writing answer may not be longer than this many characters per word of its {@code maxWords}. */
    static final int CHARS_PER_MAX_WORD = 15;
    private static final Logger log = LoggerFactory.getLogger(EssaySubmissionFlow.class);

    private final WritingSubmissionRepository essays;
    private final LlmUsageQuota quota;
    private final EssayGrader grader;
    private final AccessClient points;
    private final WritingSettings settings;
    private final GradingServiceSettings gradingService;
    private final MeterRegistry metrics;
    private final Clock clock = Clock.systemUTC();

    @Autowired
    public EssaySubmissionFlow(WritingSubmissionRepository essays, LlmUsageQuota quota, EssayGrader grader,
                               AccessClient points, WritingSettings settings, GradingServiceSettings gradingService,
                               MeterRegistry metrics) {
        this.essays = essays;
        this.quota = quota;
        this.grader = grader;
        this.points = points;
        this.settings = settings;
        this.gradingService = gradingService;
        this.metrics = metrics;
    }

    /**
     * What every essay needs whatever its prompt: some text, and no more characters than any prompt allows. It runs
     * before the prompt is known, so a clearly bad request is refused without reading Content.
     */
    public void requireText(String essayText) {
        if (essayText == null || essayText.isBlank()) {
            throw new LearningRequestException(422, "ESSAY_EMPTY", "Bài viết không được để trống.");
        }
        if (essayText.length() > settings.maxChars()) throw essayTooLong();
    }

    /**
     * The word count of a valid essay for its prompt. A short writing prompt is held to its own word range, and to a
     * character cap that follows its {@code maxWords}; every other prompt keeps the global limits.
     */
    public int validate(EssayPrompt prompt, String essayText) {
        if (prompt == null || !prompt.shortPrompt()) return validate(essayText);
        requireText(essayText);
        Integer min = prompt.minWords();
        Integer max = prompt.maxWords();
        if (min == null || max == null || min < 1 || max < min || prompt.checklist().isEmpty()) {
            throw new LearningRequestException(503, "ESSAY_PROMPT_INVALID",
                    "Đề viết ngắn này chưa được cấu hình đầy đủ. Vui lòng thử lại sau.");
        }
        if (essayText.length() > Math.min((long) max * CHARS_PER_MAX_WORD, settings.maxChars())) throw essayTooLong();
        int words = WritingScore.countWords(essayText);
        if (words < min) {
            throw new LearningRequestException(422, "ESSAY_TOO_SHORT", "Bài viết cần tối thiểu " + min + " từ.");
        }
        if (words > max) throw essayTooLong();
        return words;
    }

    /** The word count of a valid essay. */
    public int validate(String essayText) {
        if (essayText == null || essayText.isBlank()) {
            throw new LearningRequestException(422, "ESSAY_EMPTY", "Bài viết không được để trống.");
        }
        if (essayText.length() > settings.maxChars()) throw essayTooLong();
        int words = WritingScore.countWords(essayText);
        if (words < settings.minWords()) {
            throw new LearningRequestException(422, "ESSAY_TOO_SHORT",
                    "Bài viết cần tối thiểu " + settings.minWords() + " từ.");
        }
        if (words > settings.maxWords()) throw essayTooLong();
        return words;
    }

    /**
     * True when an essay sent now could not be graded at all. Only known for essays graded here; grading-service answers
     * for itself, with a failure the learner sees like any other.
     */
    public boolean graderUnavailable() { return !gradingService.writingEnabled() && !grader.available(); }

    /** Called in the submission transaction so the job cannot claim an unavailable submission. */
    public WritingSubmission preserveUnavailable(WritingSubmission submission, boolean unavailable) {
        if (unavailable) {
            submission.fail("LLM_UNAVAILABLE");
            if (!essays.save(submission)) throw gradingInProgress();
        }
        return submission;
    }

    public void requireGraderAvailable() {
        if (graderUnavailable()) throw gradingUnavailable(null);
    }

    /** An unreadable subscription is not taken for "no Premium": a Premium learner must not be charged points. */
    public boolean premiumLearner() {
        try {
            return premiumStatus();
        } catch (AccessUnavailableException exception) {
            throw new LearningRequestException(503, "ENTITLEMENT_UNAVAILABLE",
                    "Chưa kiểm tra được gói Premium. Vui lòng thử lại sau.");
        }
    }

    public boolean premiumStatus() {
        return points.premium();
    }

    public void requireBalance(boolean premium) {
        if (premium) return;
        long balance;
        try {
            balance = points.balance();
        } catch (AccessUnavailableException exception) {
            throw new LearningRequestException(503, "PAYMENT_UNAVAILABLE", "Dịch vụ thanh toán tạm thời không khả dụng.");
        }
        if (balance < settings.pointCost()) {
            throw new LearningRequestException(402, "INSUFFICIENT_POINTS",
                    "Chấm bài cần " + settings.pointCost() + " điểm.");
        }
    }

    /** Daily quota, then the LLM grade stored as PAYMENT_PENDING; no transaction or lock is held. */
    public void grade(WritingSubmission grading, boolean premium) {
        LocalDate quotaDay = quotaDay();
        if (!takeDailyUnit(grading, quotaDay, premium)) {
            storeFailure(grading, DAILY_LIMIT_REACHED);
            throw new LearningRequestException(429, DAILY_LIMIT_REACHED, "Bạn đã đạt giới hạn số lần chấm bài trong hôm nay.");
        }
        boolean stored = false;
        try {
            EssayGrader.GradedEssay graded;
            try {
                graded = grader.grade(grading.prompt(), grading.essayText());
            } catch (WritingGradingException exception) {
                storeFailure(grading, exception.getCode());
                log.warn("Essay grading failed: submissionId={}, code={}", grading.id(), exception.getCode());
                throw gradingUnavailable(grading.id());
            } catch (LearningRequestException exception) {
                if (!"AI_BUSY".equals(exception.getCode())) throw exception;
                storeFailure(grading, "AI_BUSY");
                log.warn("Essay grading failed: submissionId={}, code=AI_BUSY", grading.id());
                throw exception;
            }
            if (!storeGrade(grading, graded.grade(), graded.promptVersion())) throw gradingInProgress();
            stored = true;
        } finally {
            if (!stored) giveDailyUnitBack(grading.userId(), quotaDay);
        }
    }

    /** The calendar day an essay taken now counts against. */
    public LocalDate quotaDay() {
        return LocalDate.now(clock.withZone(ZoneId.of(settings.quotaTimezone())));
    }

    /** Counts the essay against its learner's day; false when the day is used up. An essay that costs nothing is Premium's. */
    public boolean takeDailyUnit(WritingSubmission submission, LocalDate day) {
        return takeDailyUnit(submission, day, submission.pointCost() == 0);
    }

    private boolean takeDailyUnit(WritingSubmission submission, LocalDate day, boolean premium) {
        int dailyLimit = premium ? settings.premiumDailyGradingLimit() : settings.dailyGradingLimit();
        return quota.tryConsume(submission.userId(), day, USAGE_KIND, dailyLimit);
    }

    /**
     * GRADING → PAYMENT_PENDING with the grade; false when the grading was abandoned and taken over by another request
     * meanwhile.
     */
    public boolean storeGrade(WritingSubmission submission, WritingGrade grade, String promptVersion) {
        submission.recordGrade(grade, promptVersion);
        if (!essays.save(submission)) return false;
        recordOutcome("GRADED", submission);
        DistributionSummary.builder("learning.writing.corrections").register(metrics).record(grade.corrections().size());
        return true;
    }

    /** GRADING → FAILED with the reason; nothing is charged. */
    public void storeFailure(WritingSubmission submission, String code) {
        submission.fail(code);
        essays.save(submission);
        recordOutcome(code, submission);
    }

    /**
     * Debits the grade once, then lets {@code finish} record GRADED with the ledger entry; resending a PAYMENT_PENDING
     * submission starts here.
     */
    public WritingSubmissionResult charge(WritingSubmission submission, String ledgerKey, String description,
                                          BiFunction<WritingSubmission, UUID, WritingSubmissionResult> finish) {
        if (submission.pointCost() == 0) return finish.apply(submission, null);
        UUID ledgerEntryId;
        try {
            ledgerEntryId = points.debit(submission.userId(), submission.pointCost(), submission.id(), ledgerKey,
                    description);
        } catch (InsufficientPointsException exception) {
            submission.recordPaymentFailure("INSUFFICIENT_POINTS");
            essays.save(submission);
            throw new LearningRequestException(402, "INSUFFICIENT_POINTS", "Bạn không đủ điểm để nhận kết quả chấm bài.",
                    submission.id());
        } catch (AccessUnavailableException exception) {
            submission.recordPaymentFailure("PAYMENT_UNAVAILABLE");
            essays.save(submission);
            throw new LearningRequestException(503, "PAYMENT_UNAVAILABLE", "Dịch vụ thanh toán tạm thời không khả dụng. Vui lòng thử lại sau.",
                    submission.id());
        }
        return finish.apply(submission, ledgerEntryId);
    }

    public int pointCost(boolean premium) {
        return premium ? 0 : settings.pointCost();
    }

    public long staleGradingSeconds() {
        return settings.staleGradingSeconds();
    }

    /** Gives back a unit taken by {@link #takeDailyUnit} for an essay that got no grade. */
    public void giveDailyUnitBack(UUID userId, LocalDate day) {
        try {
            quota.release(userId, day, USAGE_KIND);
        } catch (RuntimeException exception) {
            log.warn("Writing quota could not be given back: reason={}", exception.getClass().getSimpleName());
        }
    }

    private void recordOutcome(String outcome, WritingSubmission submission) {
        String source = submission.isFree() ? "free"
                : submission.practiceAttemptId() == null ? "lesson" : "practice";
        metrics.counter("learning.writing.grading", "outcome", outcome, "source", source).increment();
    }

    private static LearningRequestException essayTooLong() {
        return new LearningRequestException(422, "ESSAY_TOO_LONG", "Bài viết vượt quá độ dài cho phép.");
    }

    public static LearningRequestException gradingUnavailable(UUID submissionId) {
        return new LearningRequestException(503, "GRADING_UNAVAILABLE", "Dịch vụ chấm bài tạm thời không khả dụng; bạn chưa bị trừ điểm.",
                submissionId);
    }

    public static LearningRequestException gradingInProgress() {
        return new LearningRequestException(409, "GRADING_IN_PROGRESS", "Bài viết này đang được chấm. Vui lòng chờ kết quả.");
    }

    public static LearningRequestException paymentPending(UUID submissionId) {
        return new LearningRequestException(409, "ESSAY_PAYMENT_PENDING",
                "Bài trước của đề này đã chấm xong và đang chờ trừ điểm. Hãy xem kết quả bài đó trước.", submissionId);
    }

    public static LearningRequestException requestConflict() {
        return new LearningRequestException(409, "REQUEST_CONFLICT", "Mã yêu cầu này đã được sử dụng cho một bài nộp khác.");
    }
}
