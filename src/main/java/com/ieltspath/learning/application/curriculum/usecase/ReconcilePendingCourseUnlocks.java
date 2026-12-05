package com.ieltspath.learning.application.curriculum.usecase;

import com.ieltspath.learning.application.curriculum.port.PendingCourseUnlockWriter;
import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.InsufficientPointsException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.domain.curriculum.entity.LearnerCourseUnlock;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCourseUnlockRepository;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ReconcilePendingCourseUnlocks {
    private final LearnerCourseUnlockRepository unlocks;
    private final AccessClient access;
    private final PendingCourseUnlockWriter intentWriter;

    public ReconcilePendingCourseUnlocks(LearnerCourseUnlockRepository unlocks, AccessClient access,
                                         PendingCourseUnlockWriter intentWriter) {
        this.unlocks = unlocks;
        this.access = access;
        this.intentWriter = intentWriter;
    }

    /** Returns true when every pending debit was reconciled or cancelled; unavailable Access leaves rows pending. */
    public boolean reconcile(UUID userId) {
        boolean complete = true;
        for (LearnerCourseUnlock unlock : unlocks.findPending(userId)) {
            try {
                UUID ledgerId = unlock.pointCost() == 0 ? null : debit(unlock);
                unlocks.activate(unlock.requestId(), ledgerId);
            } catch (InsufficientPointsException exception) {
                intentWriter.cancel(unlock.requestId());
            } catch (AccessUnavailableException exception) {
                complete = false;
            }
        }
        return complete;
    }

    public UUID debit(LearnerCourseUnlock unlock) {
        UUID ledgerId = access.debit(unlock.userId(), unlock.pointCost(), "COURSE_UNLOCK", unlock.requestId(),
                unlock.requestId().toString(), "Course unlock "
                        + (unlock.skill() == null ? "COMBO" : unlock.skill().name()));
        if (ledgerId == null) throw new AccessUnavailableException(null);
        return ledgerId;
    }
}
