package com.ieltspath.learning.application.mockexam.usecase;

import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.MockPackage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;

/** The published mock exams a learner can pick, with what starting costs this learner. */
@Service
public class ListMockExamsUseCase {
    private final LearningContentClient content;
    private final AccessClient access;
    private final int freePointCost;

    public ListMockExamsUseCase(LearningContentClient content, AccessClient access,
                                @Value("${learning.mock-exam.free-point-cost:12}") int freePointCost) {
        this.content = content;
        this.access = access;
        this.freePointCost = freePointCost;
    }

    public Catalog execute() {
        boolean premium = access.premium();
        return new Catalog(premium, premium ? 0 : freePointCost, content.getMockPackages());
    }

    /** {@code pointCost} is what this learner pays to start; a Premium learner pays nothing. */
    public record Catalog(boolean premium, int pointCost, List<MockPackage> exams) {}
}
