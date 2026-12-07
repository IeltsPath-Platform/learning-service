package com.ieltspath.learning.infrastructure.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.assessment.EssayGradingCompletedV1;
import com.ieltspath.events.assessment.EssayGradingRequestedV1;
import com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore;
import com.ieltspath.learning.application.assessment.result.TestEssayGrade;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LlmUsageQuota;
import com.ieltspath.learning.application.writing.exception.WritingGradingException;
import com.ieltspath.learning.application.writing.port.EssayGradingJobStore;
import com.ieltspath.learning.application.writing.service.EssayGrader;
import com.ieltspath.learning.application.writing.service.WritingSettings;
import com.ieltspath.learning.domain.mockexam.repository.MockExamStartRepository;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Grades the essays of Assessment tests (placement, topic, course, official practice) with the grader of course and
 * free practice, calling the LLM only after the claim transaction ends. No points are charged and no learning evidence
 * is recorded here: the test result Assessment publishes carries that. Each grading takes one unit of the learner's
 * daily allowance for test essays (kept apart from Writing practice) and gives it back when it produced no grade;
 * the essays of a mock exam take none, since the learner paid for the exam.
 * A grading that fails is tried again with a growing delay, up to the configured number of attempts.
 */
@Component
@EnableScheduling
public class EssayGradingJob {
    private static final Logger log = LoggerFactory.getLogger(EssayGradingJob.class);
    /** The kind the daily allowance of test essays is counted under, apart from the Writing practice kind. */
    static final String USAGE_KIND = "ASSESSMENT_ESSAY";
    static final String DAILY_LIMIT_CODE = "DAILY_LIMIT_REACHED";
    private final EssayGradingJobStore jobs;
    private final EssayGrader grader;
    private final ObjectMapper json;
    private final LlmUsageQuota quota;
    private final AccessClient access;
    private final MockExamStartRepository mockStarts;
    private final WritingSettings settings;
    private final Clock clock;
    private final int dailyLimit;
    private final int premiumDailyLimit;
    private final int maxAttempts;
    private final int batchSize;
    private final int retrySeconds;
    private final int staleSeconds;

    @Autowired
    public EssayGradingJob(EssayGradingJobStore jobs, EssayGrader grader, ObjectMapper json, LlmUsageQuota quota,
                           AccessClient access, MockExamStartRepository mockStarts, WritingSettings settings,
                           @Value("${learning.essay-grading.max-attempts:4}") int maxAttempts,
                           @Value("${learning.essay-grading.batch-size:5}") int batchSize,
                           @Value("${learning.essay-grading.retry-delay-seconds:30}") int retrySeconds,
                           @Value("${learning.essay-grading.stale-after-seconds:300}") int staleSeconds,
                           @Value("${learning.essay-grading.daily-limit:20}") int dailyLimit,
                           @Value("${learning.essay-grading.premium-daily-limit:40}") int premiumDailyLimit) {
        this(jobs, grader, json, quota, access, mockStarts, settings, Clock.systemUTC(), maxAttempts, batchSize,
                retrySeconds, staleSeconds, dailyLimit, premiumDailyLimit);
    }

    EssayGradingJob(EssayGradingJobStore jobs, EssayGrader grader, ObjectMapper json, LlmUsageQuota quota,
                    AccessClient access, MockExamStartRepository mockStarts, WritingSettings settings, Clock clock,
                    int maxAttempts, int batchSize, int retrySeconds, int staleSeconds, int dailyLimit,
                    int premiumDailyLimit) {
        this.jobs = jobs;
        this.grader = grader;
        this.json = json;
        this.quota = quota;
        this.access = access;
        this.mockStarts = mockStarts;
        this.settings = settings;
        this.clock = clock;
        this.dailyLimit = dailyLimit;
        this.premiumDailyLimit = premiumDailyLimit;
        this.maxAttempts = maxAttempts;
        this.batchSize = batchSize;
        this.retrySeconds = retrySeconds;
        this.staleSeconds = staleSeconds;
    }

    @Scheduled(fixedDelayString = "${learning.essay-grading.poll-ms:5000}")
    public void poll() {
        Instant now = Instant.now();
        jobs.claimDue(batchSize, maxAttempts, now, now.minusSeconds(staleSeconds)).forEach(this::process);
    }

    private void process(PlacementSpeakingJobStore.Job job) {
        try {
            EssayGradingRequestedV1 request =
                    json.readValue(job.payload(), EssayGradingRequestedV1.class);
            List<TestEssayGrade> essays = new ArrayList<>();
            Map<UUID, String> versions = new java.util.HashMap<>();
            Boolean[] premium = new Boolean[1];
            // A mock exam's two essays are part of what the learner paid for, so the daily allowance does not apply.
            boolean mockExam = mockStarts.findByAttemptId(request.data().attemptId()).isPresent();
            for (var item : request.data().items()) {
                essays.add(grade(job.userId(), item, versions, premium, mockExam));
            }
            String failure = essays.stream().map(TestEssayGrade::failureCode)
                    .filter(java.util.Objects::nonNull).findFirst().orElse(null);
            // Only a run where nothing was graded is tried again: a graded essay is never paid for twice, and an
            // essay that failed alone is moved on by Assessment. A learner past the daily allowance is not tried
            // again, since waiting does not change that.
            boolean noneGraded = essays.stream().allMatch(essay -> essay.grade() == null);
            if (failure != null && noneGraded && !DAILY_LIMIT_CODE.equals(failure)
                    && job.attempts() < maxAttempts) {
                jobs.retry(job.eventId(), failure, retryAt(job.attempts()));
                log.warn("Essay grading job deferred: eventId={}, attempt={}, code={}", job.eventId(),
                        job.attempts(), failure);
                return;
            }
            publish(job, essays, versions, failure);
        } catch (Exception unexpected) {
            // The claim stays PROCESSING until it is stale; Assessment sends the request again if nothing ever arrives.
            log.error("Essay grading job failed: eventId={}, errorType={}", job.eventId(),
                    unexpected.getClass().getSimpleName());
            jobs.retry(job.eventId(), "GRADING_FAILED", retryAt(job.attempts()));
        }
    }

    /** The delay doubles with each attempt: 30 seconds after the first, then 60, 120 and so on. */
    private Instant retryAt(int attempts) {
        long delay = (long) retrySeconds << Math.min(Math.max(attempts - 1, 0), 10);
        return Instant.now().plusSeconds(delay);
    }

    private TestEssayGrade grade(UUID userId, EssayGradingRequestedV1.Item item, Map<UUID, String> versions,
                                 Boolean[] premium, boolean mockExam) {
        String essay = item.essayText();
        int words = essay.strip().split("\\s+").length;
        LocalDate day = null;
        try {
            if (!grader.available()) throw new WritingGradingException("NOT_CONFIGURED");
            if (!mockExam) {
                if (premium[0] == null) premium[0] = premium(userId);
                LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(settings.quotaTimezone())));
                if (!quota.tryConsume(userId, today, USAGE_KIND, premium[0] ? premiumDailyLimit : dailyLimit)) {
                    throw new WritingGradingException(DAILY_LIMIT_CODE);
                }
                // Only a unit that was really taken can be given back.
                day = today;
            }
            var graded = grader.grade(new EssayPrompt(item.questionVersionId(), item.stem(), item.task(),
                    item.minWords(), item.passBand(), item.chartFacts(), null, List.of(), item.knowledgePointIds()),
                    essay);
            WritingGrade grade = graded.grade();
            versions.put(item.attemptItemId(), graded.promptVersion());
            Boolean passed = item.passBand() == null || grade.overallBand() == null ? null
                    : grade.overallBand().compareTo(item.passBand()) >= 0;
            return new TestEssayGrade(item.attemptItemId(), item.task(), words, passed, essay, grade, null);
        } catch (RuntimeException failure) {
            // A call that produced no grade gives its unit back, so a model fault never costs the learner's day.
            if (day != null) releaseQuota(userId, day);
            String code = failure instanceof WritingGradingException grading ? grading.getCode() : "GRADING_FAILED";
            return new TestEssayGrade(item.attemptItemId(), item.task(), words, null, essay, null, code);
        }
    }

    /** Premium learners have the larger allowance; when Access does not answer the ordinary one applies. */
    private boolean premium(UUID userId) {
        try {
            return access.premiumOf(userId);
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private void releaseQuota(UUID userId, LocalDate day) {
        try {
            quota.release(userId, day, USAGE_KIND);
        } catch (RuntimeException exception) {
            log.warn("Test essay quota could not be given back: reason={}", exception.getClass().getSimpleName());
        }
    }

    private void publish(PlacementSpeakingJobStore.Job job, List<TestEssayGrade> essays,
                         Map<UUID, String> versions, String failure) throws Exception {
        Instant now = Instant.now();
        var items = essays.stream().map(essay -> summary(essay, versions.get(essay.attemptItemId()))).toList();
        var event = new EssayGradingCompletedV1(UUID.randomUUID(),
                EssayGradingCompletedV1.EVENT_TYPE, now, EssayGradingCompletedV1.SOURCE,
                new EssayGradingCompletedV1.Data(job.attemptId(), job.userId(), items));
        boolean anyGraded = essays.stream().anyMatch(essay -> essay.grade() != null);
        jobs.complete(job.eventId(), anyGraded ? "GRADED" : "FAILED", failure, json.writeValueAsString(essays),
                new PlacementSpeakingJobStore.OutboxEvent(event.eventId(), event.eventType(),
                        json.writeValueAsString(event), now, job.correlationId(), job.traceContext()));
    }

    /** What Assessment keeps: the band and a short comment per criterion. */
    private static EssayGradingCompletedV1.Item summary(TestEssayGrade essay, String promptVersion) {
        WritingGrade grade = essay.grade();
        if (grade == null || grade.overallBand() == null) {
            return new EssayGradingCompletedV1.Item(essay.attemptItemId(),
                    EssayGradingCompletedV1.FAILED, null, null, List.of(), List.of(), null,
                    essay.failureCode() == null ? "GRADING_FAILED" : essay.failureCode());
        }
        var criteria = grade.criteria().stream().map(criterion -> new EssayGradingCompletedV1.Criterion(
                criterion.code(), criterion.band(), java.util.stream.Stream
                .concat(criterion.strengths().stream(), criterion.improvements().stream())
                .collect(Collectors.joining(" ")))).toList();
        var focus = grade.priorities() == null ? List.<String>of()
                : grade.priorities().stream().map(WritingGrade.Priority::title).toList();
        return new EssayGradingCompletedV1.Item(essay.attemptItemId(),
                EssayGradingCompletedV1.GRADED, grade.overallBand(), grade.summary(), criteria, focus,
                promptVersion, null);
    }
}
