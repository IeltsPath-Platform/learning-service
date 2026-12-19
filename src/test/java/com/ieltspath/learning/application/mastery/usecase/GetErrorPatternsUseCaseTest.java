package com.ieltspath.learning.application.mastery.usecase;

import com.ieltspath.learning.application.mastery.port.QuestionEventLog;
import com.ieltspath.learning.application.mastery.port.QuestionEventLog.ErrorOccurrence;
import com.ieltspath.learning.application.mastery.result.ErrorPatternsResult.Item;
import com.ieltspath.learning.application.mastery.service.ErrorTrapCatalog;
import com.ieltspath.learning.application.review.service.ErrorTypeTexts;
import com.ieltspath.learning.domain.mastery.aggregate.MasteryProfile;
import com.ieltspath.learning.domain.mastery.repository.MasteryProfileRepository;
import com.ieltspath.learning.domain.mastery.vo.ErrorTraps;
import com.ieltspath.learning.domain.mastery.vo.MasteryTier;
import com.ieltspath.learning.domain.mastery.vo.QuestionEventSource;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GetErrorPatternsUseCaseTest {
    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private final UUID user = UUID.randomUUID();
    private final UUID parent = UUID.randomUUID();
    private final UUID trapMain = UUID.randomUUID();
    private final UUID trapFixed = UUID.randomUUID();
    private final QuestionEventLog events = mock(QuestionEventLog.class);
    private final ErrorTypeTexts texts = mock(ErrorTypeTexts.class);
    private final ErrorTrapCatalog traps = mock(ErrorTrapCatalog.class);
    private final MasteryProfileRepository profiles = mock(MasteryProfileRepository.class);
    private final GetErrorPatternsUseCase useCase = new GetErrorPatternsUseCase(events, texts, traps, profiles);

    @Test
    void keepsOnlyObjectiveCodesAndOrdersOpenOnesFirstThenByTimesThenRecency() {
        when(events.errorOccurrences(user, QuestionEventSource.LESSON_WRITING)).thenReturn(List.of(
                new ErrorOccurrence("FIXED_MANY", 9, T0.plusSeconds(50)),
                new ErrorOccurrence("OPEN_TWICE_OLD", 2, T0),
                new ErrorOccurrence("OPEN_TWICE_NEW", 2, T0.plusSeconds(10)),
                new ErrorOccurrence("OPEN_FIVE", 5, T0.plusSeconds(5)),
                new ErrorOccurrence("WRITING_ONLY", 30, T0),
                new ErrorOccurrence("UNKNOWN_CODE", 30, T0)));
        when(texts.byCode()).thenReturn(Map.of(
                "FIXED_MANY", new ErrorTypeTexts.Text("Fixed", "hint", List.of("READING")),
                "OPEN_TWICE_OLD", new ErrorTypeTexts.Text("Old", null, List.of("LISTENING")),
                "OPEN_TWICE_NEW", new ErrorTypeTexts.Text("New", "hint", List.of("READING", "LISTENING")),
                "OPEN_FIVE", new ErrorTypeTexts.Text("Five", "hint", List.of("READING")),
                "WRITING_ONLY", new ErrorTypeTexts.Text("Essay", "hint", List.of("WRITING"))));
        when(traps.load()).thenReturn(new ErrorTraps(
                Map.of("FIXED_MANY", trapFixed, "OPEN_FIVE", trapMain),
                Map.of(trapFixed, parent, trapMain, parent), Map.of(parent, List.of(trapFixed, trapMain))));
        when(profiles.find(any(), any())).thenReturn(Map.of(
                trapFixed, profile(trapFixed, 0.9, MasteryTier.MAINTAIN),
                trapMain, profile(trapMain, 0.35, MasteryTier.PRIORITY)));

        List<Item> items = useCase.execute(user).items();

        assertThat(items).extracting(Item::errorCode)
                .containsExactly("OPEN_FIVE", "OPEN_TWICE_NEW", "OPEN_TWICE_OLD", "FIXED_MANY");
        Item open = items.getFirst();
        assertThat(open.errorName()).isEqualTo("Five");
        assertThat(open.skills()).containsExactly("READING");
        assertThat(open.trapKnowledgePointId()).isEqualTo(trapMain);
        assertThat(open.parentKnowledgePointId()).isEqualTo(parent);
        assertThat(open.timesMade()).isEqualTo(5);
        assertThat(open.lastMadeAt()).isEqualTo(T0.plusSeconds(5));
        assertThat(open.tier()).isEqualTo("PRIORITY");
        assertThat(open.mastery()).isEqualTo(0.35);
        assertThat(open.fixed()).isFalse();
        Item fixed = items.getLast();
        assertThat(fixed.fixed()).isTrue();
        assertThat(fixed.tier()).isEqualTo("MAINTAIN");
    }

    @Test
    void aCodeWithoutATrapPointHasNoTierAndIsNotFixed() {
        when(events.errorOccurrences(user, QuestionEventSource.LESSON_WRITING))
                .thenReturn(List.of(new ErrorOccurrence("NO_TRAP", 1, T0)));
        when(texts.byCode()).thenReturn(Map.of("NO_TRAP", new ErrorTypeTexts.Text("No trap", null, List.of("READING"))));
        when(traps.load()).thenReturn(new ErrorTraps(Map.of(), Map.of(), Map.of()));
        when(profiles.find(any(), any())).thenReturn(Map.of());

        Item item = useCase.execute(user).items().getFirst();

        assertThat(item.trapKnowledgePointId()).isNull();
        assertThat(item.parentKnowledgePointId()).isNull();
        assertThat(item.tier()).isNull();
        assertThat(item.mastery()).isNull();
        assertThat(item.fixed()).isFalse();
    }

    @Test
    void returnsAnEmptyListWithoutAskingContentWhenThereAreNoErrors() {
        when(events.errorOccurrences(user, QuestionEventSource.LESSON_WRITING)).thenReturn(List.of());

        assertThat(useCase.execute(user).items()).isEmpty();
        org.mockito.Mockito.verifyNoInteractions(texts, traps, profiles);
    }

    private MasteryProfile profile(UUID kp, double mastery, MasteryTier tier) {
        return new MasteryProfile(user, kp, mastery, tier, 5, 1, T0, null, null, List.of());
    }
}
