package com.ieltspath.learning.application.assessment.usecase;

import com.ieltspath.learning.application.writing.port.TestEssayGradeStore;
import com.ieltspath.learning.application.writing.port.TestEssayGradeStore.SentEssay;
import com.ieltspath.learning.domain.shared.repository.DeletedUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Keeps an essay Assessment sent to grading-service, so its grade has a place to go. Repeated calls change nothing. */
@Service
@RequiredArgsConstructor
public class RecordSentTestEssayUseCase {
    private final TestEssayGradeStore essays;
    private final DeletedUserRepository deletedUsers;

    public void execute(SentEssay essay) {
        if (!deletedUsers.isDeleted(essay.userId())) essays.add(essay);
    }
}
