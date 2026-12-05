package com.ieltspath.learning.application.staff.service;

import com.ieltspath.learning.domain.staff.repository.StaffInsightRepository.OpenRemediation;
import com.ieltspath.learning.domain.staff.repository.StaffInsightRepository;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.LearnerFlag;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.Queue;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkKind;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Turns the sources of Examiner work into work items: open remediation and learner flags. A source becomes at most one
 * item, so syncing again adds only what is new and never reopens finished work. It reads only Learning's own data.
 */
@Component
public class WorkItemSync {
    private final StaffInsightRepository insight;

    public WorkItemSync(StaffInsightRepository insight) {
        this.insight = insight;
    }

    /** Loads the source data before the caller opens a write transaction. */
    public Loaded load() {
        return new Loaded(insight.openRemediation(), insight.openFlags());
    }

    /** Applies a previously loaded snapshot; duplicate rows are rejected by the repository's unique key. */
    public int apply(Loaded loaded) {
        int added = 0;
        for (var remediation : loaded.remediations()) {
            WorkKind kind = "MID_COURSE".equals(remediation.kind()) ? WorkKind.MID_COURSE_REMEDIATION
                    : WorkKind.POST_COURSE_REMEDIATION;
            String detail = "{\"courseId\":\"" + remediation.courseId() + "\""
                    + (remediation.topicId() == null ? "" : ",\"topicId\":\"" + remediation.topicId() + "\"") + "}";
            if (insight.addWorkItem(Queue.EXAMINER, kind, remediation.userId(), remediation.flagId(), detail)) added++;
        }
        for (var flag : loaded.flags()) {
            if (insight.addWorkItem(Queue.EXAMINER, WorkKind.LEARNER_FLAG, flag.userId(), flag.id(),
                    "{\"kind\":\"" + flag.kind() + "\"}")) added++;
        }
        return added;
    }

    /** Adds the items for everything that needs work now; returns how many were new. */
    public int sync() {
        return apply(load());
    }

    public record Loaded(List<OpenRemediation> remediations, List<LearnerFlag> flags) {
        public Loaded {
            remediations = List.copyOf(remediations);
            flags = List.copyOf(flags);
        }
    }
}
