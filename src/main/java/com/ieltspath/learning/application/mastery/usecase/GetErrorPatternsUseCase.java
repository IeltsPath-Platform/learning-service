package com.ieltspath.learning.application.mastery.usecase;

import com.ieltspath.learning.application.mastery.port.QuestionEventLog;
import com.ieltspath.learning.application.mastery.port.QuestionEventLog.ErrorOccurrence;
import com.ieltspath.learning.application.mastery.result.ErrorPatternsResult;
import com.ieltspath.learning.application.mastery.service.ErrorTrapCatalog;
import com.ieltspath.learning.application.review.service.ErrorTypeTexts;
import com.ieltspath.learning.domain.mastery.aggregate.MasteryProfile;
import com.ieltspath.learning.domain.mastery.repository.MasteryProfileRepository;
import com.ieltspath.learning.domain.mastery.vo.ErrorTraps;
import com.ieltspath.learning.domain.mastery.vo.MasteryTier;
import com.ieltspath.learning.domain.mastery.vo.QuestionEventSource;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Lists the Reading and Listening error codes the learner keeps making, with the mastery of each code's trap knowledge
 * point. Writing has its own progress panel, so essay events are left out. Content is asked first, outside any
 * transaction; the rest is local.
 */
@Service
public class GetErrorPatternsUseCase {
    private static final Set<String> OBJECTIVE_SKILLS = Set.of("READING", "LISTENING");

    private final QuestionEventLog events;
    private final ErrorTypeTexts errorTypeTexts;
    private final ErrorTrapCatalog traps;
    private final MasteryProfileRepository profiles;

    public GetErrorPatternsUseCase(QuestionEventLog events, ErrorTypeTexts errorTypeTexts, ErrorTrapCatalog traps,
                                   MasteryProfileRepository profiles) {
        this.events = events;
        this.errorTypeTexts = errorTypeTexts;
        this.traps = traps;
        this.profiles = profiles;
    }

    public ErrorPatternsResult execute(UUID userId) {
        List<ErrorOccurrence> occurrences = events.errorOccurrences(userId, QuestionEventSource.LESSON_WRITING);
        if (occurrences.isEmpty()) return new ErrorPatternsResult(List.of());
        // A code Content does not know, or that is not a Reading or Listening code, is not shown.
        Map<String, ErrorTypeTexts.Text> texts = errorTypeTexts.byCode();
        List<ErrorOccurrence> shown = occurrences.stream().filter(occurrence -> isObjective(texts.get(occurrence.code())))
                .toList();
        if (shown.isEmpty()) return new ErrorPatternsResult(List.of());

        ErrorTraps catalog = traps.load();
        Set<UUID> trapIds = shown.stream().map(occurrence -> catalog.trapKpByCode().get(occurrence.code()))
                .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, MasteryProfile> profileByTrap = profiles.find(userId, trapIds);

        return new ErrorPatternsResult(shown.stream().map(occurrence -> {
            ErrorTypeTexts.Text text = texts.get(occurrence.code());
            UUID trap = catalog.trapKpByCode().get(occurrence.code());
            MasteryProfile profile = trap == null ? null : profileByTrap.get(trap);
            return new ErrorPatternsResult.Item(occurrence.code(), text.name(), text.fixHint(), text.skills(), trap,
                    trap == null ? null : catalog.parentByTrapKp().get(trap), occurrence.count(), occurrence.lastAt(),
                    profile == null ? null : profile.tier().name(), profile == null ? null : profile.mastery(),
                    profile != null && profile.tier() == MasteryTier.MAINTAIN);
        }).sorted(Comparator.comparing(ErrorPatternsResult.Item::fixed)
                .thenComparing(Comparator.comparingInt(ErrorPatternsResult.Item::timesMade).reversed())
                .thenComparing(Comparator.comparing(ErrorPatternsResult.Item::lastMadeAt).reversed())
                .thenComparing(ErrorPatternsResult.Item::errorCode)).toList());
    }

    private static boolean isObjective(ErrorTypeTexts.Text text) {
        return text != null && text.skills().stream().anyMatch(OBJECTIVE_SKILLS::contains);
    }
}
