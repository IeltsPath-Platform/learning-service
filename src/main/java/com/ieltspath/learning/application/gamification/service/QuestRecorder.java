package com.ieltspath.learning.application.gamification.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.ieltspath.learning.application.mastery.service.QuestionEventsAppended;
import com.ieltspath.learning.application.shared.port.LearnerLock;

import java.util.Set;
import java.util.UUID;
import java.util.Optional;

/**
 * Advances a learner's daily quests with the answers their submission wrote. It runs before the submission commits, so
 * progress, the XP reward and the queued points commit together with the answers. The first answers of a day find no
 * quests yet, and making them asks Content: that waits for the commit and then runs in a transaction of its own.
 */
@Component
public class QuestRecorder {
    private static final Logger log = LoggerFactory.getLogger(QuestRecorder.class);

    private final QuestService quests;
    private final LearnerLock lock;
    private final TransactionTemplate outside;
    private final TransactionTemplate fresh;

    public QuestRecorder(QuestService quests, LearnerLock lock, PlatformTransactionManager transactionManager) {
        this.quests = quests;
        this.lock = lock;
        this.outside = new TransactionTemplate(transactionManager);
        this.outside.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        this.fresh = new TransactionTemplate(transactionManager);
        this.fresh.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT, fallbackExecution = true)
    public void onAnswers(QuestionEventsAppended appended) {
        if (quests.recordIfMade(appended.userId(), appended.submittedAnswers())) return;
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            makeAndRecord(appended);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                makeAndRecord(appended);
            }
        });
    }

    /** The answers are already committed, so a failure here is only logged: the next answers make the quests. */
    private void makeAndRecord(QuestionEventsAppended appended) {
        UUID userId = appended.userId();
        try {
            outside.executeWithoutResult(suspended -> {
                Optional<Set<UUID>> practicable = quests.practicablePoints();
                fresh.executeWithoutResult(status -> {
                    lock.lock(userId);
                    quests.record(userId, appended.submittedAnswers(), practicable);
                });
            });
        } catch (RuntimeException failure) {
            log.warn("Quest progress was not recorded: userId={}, errorType={}", userId,
                    failure.getClass().getSimpleName());
        }
    }
}
