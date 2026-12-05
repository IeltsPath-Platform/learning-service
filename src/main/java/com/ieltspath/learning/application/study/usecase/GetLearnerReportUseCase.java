package com.ieltspath.learning.application.study.usecase;

import com.ieltspath.learning.application.mastery.port.QuestionEventLog.EventStats;
import com.ieltspath.learning.application.mastery.port.QuestionEventLog.RecentEvent;
import com.ieltspath.learning.application.mastery.port.QuestionEventLog;
import com.ieltspath.learning.application.mastery.service.ErrorTrapCatalog;
import com.ieltspath.learning.application.mastery.service.KnowledgePointDirectory;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.study.port.LearnerGoalClient;
import com.ieltspath.learning.application.study.result.LearnerReportResult.Action;
import com.ieltspath.learning.application.study.result.LearnerReportResult.ErrorEntry;
import com.ieltspath.learning.application.study.result.LearnerReportResult.ErrorTrapPoint;
import com.ieltspath.learning.application.study.result.LearnerReportResult.EstimatedBand;
import com.ieltspath.learning.application.study.result.LearnerReportResult.EvidenceEntry;
import com.ieltspath.learning.application.study.result.LearnerReportResult.FocusPoint;
import com.ieltspath.learning.application.study.result.LearnerReportResult.KnowledgePointReport;
import com.ieltspath.learning.application.study.result.LearnerReportResult.NextBandHint;
import com.ieltspath.learning.application.study.result.LearnerReportResult.Score;
import com.ieltspath.learning.application.study.result.LearnerReportResult.SkillSummary;
import com.ieltspath.learning.application.study.result.LearnerReportResult.Target;
import com.ieltspath.learning.application.study.result.LearnerReportResult;
import com.ieltspath.learning.application.study.result.SnapshotReportResult;
import com.ieltspath.learning.application.study.service.SnapshotService;
import com.ieltspath.learning.domain.assessment.repository.LearnerPlacementRepository;
import com.ieltspath.learning.domain.assessment.service.BandEstimator;
import com.ieltspath.learning.domain.assessment.service.BandProjection;
import com.ieltspath.learning.domain.mastery.aggregate.MasteryProfile;
import com.ieltspath.learning.domain.mastery.repository.MasteryProfileRepository;
import com.ieltspath.learning.domain.mastery.service.MainErrorRule;
import com.ieltspath.learning.domain.mastery.service.SkillRollup;
import com.ieltspath.learning.domain.mastery.vo.ErrorTraps;
import com.ieltspath.learning.domain.mastery.vo.MasteryTier;
import com.ieltspath.learning.domain.review.repository.DiagnosticRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.PendingReview;
import com.ieltspath.learning.domain.study.repository.SnapshotRepository;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Builds the Score / Errors / Evidence / Action report from the stored mastery profiles. */
@Service
public class GetLearnerReportUseCase {
    private static final int RECENT_EVIDENCE = 5;
    private static final int FOCUS_POINTS = 3;

    private final MasteryProfileRepository profiles;
    private final QuestionEventLog events;
    private final ReviewItemRepository reviews;
    private final KnowledgePointDirectory directory;
    private final DiagnosticRepository diagnostics;
    private final LearnerPlacementRepository placements;
    private final LearnerGoalClient goals;
    private final SnapshotRepository snapshots;
    private final SnapshotService snapshotService;
    private final ErrorTrapCatalog trapCatalog;
    private final Clock clock = Clock.systemUTC();

    @Autowired
    public GetLearnerReportUseCase(MasteryProfileRepository profiles, QuestionEventLog events,
                                   ReviewItemRepository reviews, KnowledgePointDirectory directory,
                                   DiagnosticRepository diagnostics, LearnerPlacementRepository placements,
                                   LearnerGoalClient goals, SnapshotRepository snapshots,
                                   SnapshotService snapshotService, ErrorTrapCatalog trapCatalog) {
        this.diagnostics = diagnostics;
        this.placements = placements;
        this.goals = goals;
        this.snapshots = snapshots;
        this.snapshotService = snapshotService;
        this.profiles = profiles;
        this.events = events;
        this.reviews = reviews;
        this.directory = directory;
        this.trapCatalog = trapCatalog;
    }

    @Transactional(readOnly = true)
    public LearnerReportResult execute(UUID userId) {
        Instant now = clock.instant();
        List<MasteryProfile> stored = profiles.findAll(userId);
        if (stored.isEmpty()) return withSummary(userId, now, List.of(), new BandEstimator.Catalog());

        List<UUID> pointIds = stored.stream().map(MasteryProfile::knowledgePointId).toList();
        Map<UUID, EventStats> stats = events.statsByKnowledgePoint(userId, pointIds,
                now.minus(MasteryProfileUpdater.STATS_WINDOW));
        Map<UUID, List<RecentEvent>> recent = events.recentByKnowledgePoint(userId, pointIds, RECENT_EVIDENCE);
        Map<UUID, UUID> pendingReviews = new HashMap<>();
        for (PendingReview review : reviews.findPending(userId)) {
            if (!review.blocking()) continue;
            pendingReviews.putIfAbsent(review.knowledgePointId(), review.reviewId());
        }
        Set<UUID> diagnosing = diagnostics.probingRootKnowledgePoints(userId);
        Map<UUID, KnowledgePointDirectory.Entry> described = directory.describeForDisplay(true);
        if (described == null || described.isEmpty()) described = directory.describeForDisplay();
        final Map<UUID, KnowledgePointDirectory.Entry> pointDirectory = described;
        List<MasteryProfile> trapProfiles = profiles.findErrorTrapProfiles(userId);
        var trapCatalogEntries = trapCatalog == null ? null : trapCatalog.load();
        Map<UUID, List<ErrorTrapPoint>> trapsByParent = new HashMap<>();
        if (trapCatalogEntries != null) {
            for (MasteryProfile trap : trapProfiles) {
                if (trap.evidenceCount() == 0) continue;
                UUID parentId = trapCatalogEntries.parentByTrapKp().get(trap.knowledgePointId());
                var meta = pointDirectory.get(trap.knowledgePointId());
                if (parentId == null || meta == null) continue;
                String errorCode = trapCatalogEntries.trapKpByCode().entrySet().stream()
                        .filter(entry -> entry.getValue().equals(trap.knowledgePointId()))
                        .map(Map.Entry::getKey).findFirst().orElse(null);
                trapsByParent.computeIfAbsent(parentId, ignored -> new java.util.ArrayList<>())
                        .add(new ErrorTrapPoint(trap.knowledgePointId(), errorCode, meta.name(), trap.tier().name(),
                                trap.mastery(), trap.evidenceCount()));
            }
        }

        List<KnowledgePointReport> report = stored.stream().map(profile -> {
            var meta = pointDirectory.getOrDefault(profile.knowledgePointId(), KnowledgePointDirectory.Entry.UNKNOWN);
            EventStats pointStats = stats.get(profile.knowledgePointId());
            return new KnowledgePointReport(profile.knowledgePointId(), meta.code(), meta.name(), meta.skill(),
                    meta.band(), new Score(profile.mastery(), profile.tier().name(), profile.evidenceCount()),
                    mainErrorEntries(profile.knowledgePointId(), pointStats, trapProfiles, trapCatalogEntries),
                    recent.getOrDefault(profile.knowledgePointId(), List.of()).stream()
                            .map(event -> new EvidenceEntry(event.questionVersionId(), event.correct(),
                                    event.durationMs(), event.source().value(), event.errorCode(), event.at(),
                                    event.revisionNo(), event.revisionDelta()))
                            .toList(),
                    action(profile, pendingReviews.get(profile.knowledgePointId()),
                            diagnosing.contains(profile.knowledgePointId()), now),
                    trapsByParent.getOrDefault(profile.knowledgePointId(), List.of()));
        }).sorted(Comparator.<KnowledgePointReport>comparingInt(point -> MasteryTier.valueOf(point.score().tier()).ordinal())
                .thenComparingDouble(point -> point.score().mastery())
                .thenComparing(point -> point.code() == null ? "￿" : point.code())).toList();
        // Error-trap children are nested under their parent and never count toward a band's coverage.
        Set<UUID> trapKps = trapCatalogEntries == null ? Set.of() : trapCatalogEntries.parentByTrapKp().keySet();
        BandEstimator.Catalog catalog = new BandEstimator.Catalog();
        pointDirectory.forEach((id, meta) -> { if (!trapKps.contains(id)) catalog.add(meta.skill(), meta.band()); });
        return withSummary(userId, now, report, catalog);
    }

    private static List<ErrorEntry> mainErrorEntries(UUID parentId, EventStats stats,
                                                      List<MasteryProfile> trapProfiles,
                                                      ErrorTraps catalog) {
        if (catalog == null) return stats == null ? List.of() : stats.errors().stream()
                .map(error -> new ErrorEntry(error.code(), error.count())).toList();
        String main = MainErrorRule.mainErrorCode(parentId, trapProfiles, catalog).orElse(null);
        if (main == null) return List.of();
        int count = stats == null ? 0 : stats.errors().stream().filter(error -> main.equals(error.code()))
                .mapToInt(QuestionEventLog.ErrorCount::count).sum();
        return List.of(new ErrorEntry(main, count));
    }

    /** Adds the per-skill view, the points to focus on, the estimated band and the learner's target to the report. */
    private LearnerReportResult withSummary(UUID userId, Instant generatedAt, List<KnowledgePointReport> report,
                                            BandEstimator.Catalog catalog) {
        BigDecimal placement = placements.find(userId).map(found -> found.band().value()).orElse(null);
        List<BandEstimator.Point> points = report.stream().filter(point -> point.skill() != null)
                .map(point -> new BandEstimator.Point(point.knowledgeId(), point.skill().toUpperCase(Locale.ROOT),
                        point.band(), MasteryTier.valueOf(point.score().tier()), point.score().mastery()))
                .toList();
        BandEstimator.Estimate estimate = BandEstimator.estimate(points, placement, catalog);
        EstimatedBand band = new EstimatedBand(estimate.overall(), true, estimate.speakingIncluded(),
                estimate.hints().stream()
                        .map(hint -> new NextBandHint(hint.skill(), hint.nextBand(), hint.pointIds())).toList());
        // One call to the User Service per report, outside any loop; no goal simply leaves the target out.
        Target target = goals.goal(userId).filter(goal -> goal.targetBand() != null || goal.examDate() != null)
                .map(goal -> new Target(goal.targetBand(),
                        goal.targetBand() == null || estimate.overall() == null ? null
                                : goal.targetBand().subtract(estimate.overall()), goal.examDate(),
                        projection(userId, goal.targetBand())))
                .orElse(null);
        return new LearnerReportResult(userId, generatedAt, report, skillSummaries(report, estimate),
                focus(report), band, target, placement);
    }

    /** The date the target is reached at the pace of the last weeks, from the weekly snapshots; null without a target. */
    private SnapshotReportResult.Projection projection(UUID userId, BigDecimal targetBand) {
        if (targetBand == null) return null;
        LocalDate last = snapshotService.lastWeekStart();
        List<BandProjection.WeekBand> weeks = snapshots.range(SnapshotRepository.Period.WEEK, userId,
                last.minusWeeks(BandProjection.WEEKS_FITTED + 3L), last).stream()
                .map(snapshot -> new BandProjection.WeekBand(snapshot.start(), snapshot.estimatedBand())).toList();
        BandProjection.Projection projected = BandProjection.project(weeks, targetBand);
        return new SnapshotReportResult.Projection(projected.date(), projected.reason());
    }

    private static List<SkillSummary> skillSummaries(List<KnowledgePointReport> report,
                                                     BandEstimator.Estimate estimate) {
        List<SkillRollup.Item> items = report.stream()
                .map(point -> new SkillRollup.Item(point.skill(), MasteryTier.valueOf(point.score().tier()),
                        point.score().mastery(), point.score().evidenceCount())).toList();
        return SkillRollup.summarize(items).stream()
                .map(summary -> new SkillSummary(summary.skill(), summary.mastery(), summary.tierCounts(),
                        summary.kpCount(), estimate.skillBands().get(summary.skill())))
                .toList();
    }

    /** The weakest points still being built, those that block a review first. */
    private static List<FocusPoint> focus(List<KnowledgePointReport> report) {
        return report.stream()
                .filter(point -> point.score().tier().equals(MasteryTier.PRIORITY.name())
                        || point.score().tier().equals(MasteryTier.CONSOLIDATE.name()))
                .sorted(Comparator.<KnowledgePointReport>comparingInt(point -> blocked(point) ? 0 : 1)
                        .thenComparingDouble(point -> point.score().mastery()))
                .limit(FOCUS_POINTS)
                .map(point -> new FocusPoint(point.knowledgeId(), point.code(), point.name(), point.skill(),
                        point.score().mastery(), point.score().tier(), blocked(point)))
                .toList();
    }

    private static boolean blocked(KnowledgePointReport point) {
        return point.action().type().equals("REVIEW_REQUIRED") || point.action().type().equals("DIAGNOSING");
    }

    private static Action action(MasteryProfile profile, UUID pendingReviewId, boolean diagnosing, Instant now) {
        if (pendingReviewId != null) {
            return new Action(diagnosing ? "DIAGNOSING" : "REVIEW_REQUIRED", pendingReviewId, null);
        }
        return switch (profile.tier()) {
            case PRIORITY, INSUFFICIENT -> new Action("NONE", null, profile.nextReviewAt());
            case CONSOLIDATE -> new Action("CONSOLIDATE", null, profile.nextReviewAt());
            case MAINTAIN -> profile.nextReviewAt() != null && !profile.nextReviewAt().isAfter(now)
                    ? new Action("MAINTAIN_DUE", null, profile.nextReviewAt())
                    : new Action("NONE", null, profile.nextReviewAt());
        };
    }
}
