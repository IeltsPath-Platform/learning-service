package com.ieltspath.learning.application.staff.port;

import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkItem;
import com.ieltspath.search.CursorPage;
import com.ieltspath.search.SearchRequest;
import java.util.UUID;

public interface WorkItemSearch {
    CursorPage<WorkItem> search(UUID examiner, SearchRequest request, String status, String kind);
}
