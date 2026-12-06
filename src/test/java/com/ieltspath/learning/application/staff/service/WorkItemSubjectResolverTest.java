package com.ieltspath.learning.application.staff.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.Queue;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkItem;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkKind;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkItemSubjectResolverTest {
    private final WorkItemSubjectResolver resolver = new WorkItemSubjectResolver(new ObjectMapper());

    private static WorkItem item(WorkKind kind, UUID subjectRef, String detail) {
        return new WorkItem(UUID.randomUUID(), Queue.EXAMINER, kind, null, subjectRef, detail, WorkStatus.OPEN, null,
                null, null, null, false, Instant.now(), Instant.now());
    }

    @Test
    void learnerFlagsAndRemediationHaveNoSubject() {
        Map<UUID, Map<String, Object>> subjects = resolver.resolve(List.of(
                item(WorkKind.LEARNER_FLAG, UUID.randomUUID(), "{}"),
                item(WorkKind.MID_COURSE_REMEDIATION, UUID.randomUUID(), "{}")));

        assertTrue(subjects.isEmpty());
    }

    @Test
    void anAiResultReportNamesItsResultKindAndReason() {
        UUID report = UUID.randomUUID();
        WorkItem reported = item(WorkKind.AI_RESULT_REPORT, report,
                "{\"subjectType\":\"SPEAKING_SUBMISSION\",\"reason\":\"WRONG_SCORE\",\"dueAt\":\"2026-12-05T08:00:00Z\"}");

        Map<String, Object> subject = resolver.resolve(List.of(reported)).get(reported.id());

        assertEquals("AI_RESULT_REPORT", subject.get("type"));
        assertEquals(report, subject.get("id"));
        assertEquals("SPEAKING_SUBMISSION", subject.get("subjectType"));
        assertEquals("WRONG_SCORE", subject.get("reason"));
        assertEquals("2026-12-05T08:00:00Z", subject.get("dueAt"));
    }

    @Test
    void aReportMadeBeforeReportsHadADeadlineCarriesNone() {
        WorkItem reported = item(WorkKind.AI_RESULT_REPORT, UUID.randomUUID(), "{\"subjectType\":\"WRITING_SUBMISSION\"}");

        assertNull(resolver.resolve(List.of(reported)).get(reported.id()).get("dueAt"));
    }

    @Test
    void aReportWithUnreadableDetailHasNoSubjectButTheListStillResolves() {
        WorkItem broken = item(WorkKind.AI_RESULT_REPORT, UUID.randomUUID(), "not json");
        WorkItem good = item(WorkKind.AI_RESULT_REPORT, UUID.randomUUID(), "{\"subjectType\":\"ESSAY\"}");

        Map<UUID, Map<String, Object>> subjects = resolver.resolve(List.of(broken, good));

        assertNull(subjects.get(broken.id()));
        assertEquals("AI_RESULT_REPORT", subjects.get(good.id()).get("type"));
    }
}
