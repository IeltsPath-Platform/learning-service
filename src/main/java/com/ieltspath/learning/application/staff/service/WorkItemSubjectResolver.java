package com.ieltspath.learning.application.staff.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkItem;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkKind;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Says what each work item is about. Only a report of an AI result has a subject; it is read from the item's own
 * detail, so listing the queue never calls another service.
 */
@Component
public class WorkItemSubjectResolver {
    private final ObjectMapper json;

    public WorkItemSubjectResolver(ObjectMapper json) {
        this.json = json;
    }

    /** The subject of each item by item id; an item without a subject is absent. */
    public Map<UUID, Map<String, Object>> resolve(List<WorkItem> items) {
        Map<UUID, Map<String, Object>> subjects = new LinkedHashMap<>();
        for (WorkItem item : items) {
            if (item.kind() != WorkKind.AI_RESULT_REPORT) continue;
            Map<String, Object> report = aiResultReport(item);
            if (report != null) subjects.put(item.id(), report);
        }
        return subjects;
    }

    /** A report names its result kind and reason in the item's detail. */
    private Map<String, Object> aiResultReport(WorkItem item) {
        try {
            JsonNode detail = json.readTree(item.detail());
            Map<String, Object> subject = new LinkedHashMap<>();
            subject.put("type", "AI_RESULT_REPORT");
            subject.put("id", item.subjectRef());
            subject.put("subjectType", detail.path("subjectType").asText(null));
            subject.put("reason", detail.path("reason").asText(null));
            // Items made before reports had a deadline carry none.
            subject.put("dueAt", detail.path("dueAt").asText(null));
            return subject;
        } catch (Exception malformed) {
            return null;
        }
    }
}
