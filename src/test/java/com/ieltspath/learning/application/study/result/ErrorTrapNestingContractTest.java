package com.ieltspath.learning.application.study.result;

import com.ieltspath.learning.application.curriculum.usecase.GetLearnerTreeUseCase.Node;
import com.ieltspath.learning.application.study.result.LearnerReportResult.Action;
import com.ieltspath.learning.application.study.result.LearnerReportResult.KnowledgePointReport;
import com.ieltspath.learning.application.study.result.LearnerReportResult.Score;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ErrorTrapNestingContractTest {
    @Test
    void reportParentsAndKnowledgeTreeNodesExposeChildTrapArrays() {
        UUID parent = UUID.randomUUID();
        KnowledgePointReport report = new KnowledgePointReport(parent, "PARENT", "Parent", "READING", null,
                new Score(.8, "MAINTAIN", 10), List.of(), List.of(), new Action("NONE", null, null));
        Node node = new Node(parent, "PARENT", "Parent", "READING", "PROCEDURE", null, null,
                .8, "MAINTAIN", 10, null, List.of(), true);

        assertThat(report.errorTraps()).isEmpty();
        assertThat(node.errorTraps()).isEmpty();
    }
}
