package com.ieltspath.learning.application.staff.usecase;

import com.ieltspath.learning.application.staff.port.WorkItemSearch;
import com.ieltspath.learning.application.staff.result.WorkItemView;
import com.ieltspath.learning.application.staff.service.WorkItemSubjectResolver;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkKind;
import com.ieltspath.search.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Set;
import java.util.UUID;

/** Searches the Examiner work queue. Items are written where their cause happens (a learner's AI result report). */
@Service
public class SearchWorkItemsUseCase {
    private final WorkItemSearch search;
    private final WorkItemSubjectResolver subjects;
    public SearchWorkItemsUseCase(WorkItemSearch search, WorkItemSubjectResolver subjects) {
        this.search = search; this.subjects = subjects;
    }

    @Transactional(readOnly = true)
    public CursorPage<WorkItemView> execute(UUID examiner, SearchRequest request, String queue, String status, String kind) {
        if (!queue.isEmpty() && !queue.equals("EXAMINER"))
            throw new InvalidSearchException("INVALID_QUEUE", "Hàng công việc không hợp lệ.");
        if (!Set.of("", "ACTIVE", "OPEN", "IN_PROGRESS", "DONE").contains(status))
            throw new InvalidSearchException("INVALID_STATUS", "Trạng thái công việc không hợp lệ.");
        if (!kind.isEmpty()) {
            try { WorkKind.valueOf(kind); }
            catch (IllegalArgumentException ex) { throw new InvalidSearchException("INVALID_KIND", "Loại công việc không hợp lệ."); }
        }
        request = request.withSort("CREATED_ASC", Set.of("CREATED_ASC", "CREATED_DESC"));
        var page = search.search(examiner, request, status, kind);
        var named = subjects.resolve(page.content());
        return page.map(item -> new WorkItemView(item, named.get(item.id())));
    }
}
