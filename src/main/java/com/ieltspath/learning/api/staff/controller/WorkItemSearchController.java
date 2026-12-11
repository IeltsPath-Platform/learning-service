package com.ieltspath.learning.api.staff.controller;

import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.application.staff.usecase.SearchWorkItemsUseCase;
import com.ieltspath.search.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
public class WorkItemSearchController {
    private final CurrentUserProvider currentUser;
    private final SearchWorkItemsUseCase search;
    public WorkItemSearchController(CurrentUserProvider currentUser, SearchWorkItemsUseCase search) { this.currentUser = currentUser; this.search = search; }

    @GetMapping("/api/learning/admin/work-items/search")
    @PreAuthorize("hasRole('EXAMINER')")
    public CursorPage<StaffAdminController.WorkItemResponse> search(
            @RequestParam(defaultValue="") String q, @RequestParam(defaultValue="20") int size,
            @RequestParam(required=false) String cursor, @RequestParam(defaultValue="false") boolean includeTotal,
            @RequestParam(defaultValue="") String sort, @RequestParam(defaultValue="") String queue,
            @RequestParam(defaultValue="") String status, @RequestParam(defaultValue="") String kind) {
        return search.execute(currentUser.requireUserId(), new SearchRequest(q,size,cursor,includeTotal,sort), queue,status,kind)
                .map(StaffAdminController.WorkItemResponse::from);
    }

    /** New search binding uses 400; legacy Learning endpoints retain their existing 422 contract. */
    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    public org.springframework.http.ResponseEntity<java.util.Map<String,Object>> invalidParameter() {
        return org.springframework.http.ResponseEntity.badRequest().body(java.util.Map.of(
                "status",400,"code","INVALID_FILTER","message","Tham số tìm kiếm không hợp lệ."));
    }
}
