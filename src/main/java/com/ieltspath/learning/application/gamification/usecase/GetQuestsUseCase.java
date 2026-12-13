package com.ieltspath.learning.application.gamification.usecase;

import com.ieltspath.learning.application.gamification.service.QuestService;
import com.ieltspath.learning.application.mastery.service.KnowledgePointDirectory;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.service.RemoteReads;
import com.ieltspath.learning.domain.gamification.repository.QuestRepository.Quest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Today's quests of the learner, made on first read of the day. */
@Service
public class GetQuestsUseCase {
    public record Target(UUID knowledgePointId, String code, String name) {}

    public record Item(String type, int required, int progress, boolean completed, int xpReward, int pointsReward,
                       Target target) {}

    public record QuestsView(LocalDate date, int completed, List<Item> quests) {}

    private final LearnerLock lock;
    private final QuestService quests;
    private final KnowledgePointDirectory directory;

    private final TransactionTemplate transaction;

    private record Day(LocalDate date, List<Quest> quests) {}

    public GetQuestsUseCase(LearnerLock lock, QuestService quests, KnowledgePointDirectory directory,
                            TransactionTemplate transaction) {
        this.transaction = transaction;
        this.lock = lock;
        this.quests = quests;
        this.directory = directory;
    }

    /** Both reads of Content happen with no transaction and no learner lock held. */
    public QuestsView view(UUID userId) {
        Day day = RemoteReads.run(transaction, reads -> {
            lock.lock(userId);
            LocalDate today = quests.today(userId);
            return new Day(today, quests.ensureToday(userId, today,
                    () -> reads.get(RemoteReads.key("practicablePoints"), quests::practicablePoints)));
        });
        LocalDate today = day.date();
        List<Quest> todays = day.quests();
        boolean hasTarget = todays.stream().anyMatch(quest -> quest.targetKnowledgePointId() != null);
        // The directory is one call to Content, asked only when a quest names a point.
        Map<UUID, KnowledgePointDirectory.Entry> described = hasTarget ? directory.describeForDisplay() : Map.of();
        List<Item> items = todays.stream().map(quest -> new Item(quest.type(), quest.required(), quest.progress(),
                quest.completed(), quest.xpReward(), quest.pointsReward(), target(quest, described))).toList();
        return new QuestsView(today, (int) items.stream().filter(Item::completed).count(), items);
    }

    private static Target target(Quest quest, Map<UUID, KnowledgePointDirectory.Entry> described) {
        if (quest.targetKnowledgePointId() == null) return null;
        KnowledgePointDirectory.Entry meta = described.getOrDefault(quest.targetKnowledgePointId(),
                KnowledgePointDirectory.Entry.UNKNOWN);
        return new Target(quest.targetKnowledgePointId(), meta.code(), meta.name());
    }
}
