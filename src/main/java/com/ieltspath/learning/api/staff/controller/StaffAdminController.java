package com.ieltspath.learning.api.staff.controller;

import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.application.staff.result.WorkItemPage;
import com.ieltspath.learning.application.staff.result.WorkItemView;
import com.ieltspath.learning.application.staff.usecase.StaffWorkUseCase;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.FlagStatus;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.LearnerFlag;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.Queue;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkItem;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkKind;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkStatus;
import jakarta.validation.constraints.NotNull;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The staff area of Learning: anomaly flags and the Examiner work queue.
 */
@RestController
@RequestMapping("/api/learning")
public class StaffAdminController {
    private final CurrentUserProvider currentUser;
    private final StaffWorkUseCase work;

    public StaffAdminController(CurrentUserProvider currentUser, StaffWorkUseCase work) {
        this.currentUser = currentUser;
        this.work = work;
    }

    @GetMapping("/admin/work-items")
    @PreAuthorize("hasRole('EXAMINER')")
    public WorkItemPageResponse workItems(@RequestParam(name = "queue", required = false) Queue queue,
                                          @RequestParam(name = "status", required = false) String status,
                                          @RequestParam(name = "kind", required = false) String kind,
                                          @RequestParam(name = "q", required = false) String query,
                                          @RequestParam(name = "page", defaultValue = "0") int page,
                                          @RequestParam(name = "size", defaultValue = "25") int size,
                                          Authentication authentication) {
        WorkStatus parsedStatus = parseStatus(status);
        WorkKind parsedKind = parseKind(kind);
        WorkItemPage result = query == null || query.isBlank()
                ? work.listPageWithSubjects(queues(authentication), queue, parsedStatus, parsedKind, "ACTIVE".equals(status), page, size)
                : work.listPageWithSubjects(queues(authentication), queue, parsedStatus, parsedKind, "ACTIVE".equals(status), page, size, query.trim());
        return new WorkItemPageResponse(result.content().stream().map(WorkItemResponse::from).toList(),
                result.page(), result.size(), result.totalElements(), result.totalPages());
    }

    private static WorkStatus parseStatus(String status) {
        if (status == null || status.isBlank() || "ACTIVE".equals(status)) return null;
        try { return WorkStatus.valueOf(status); }
        catch (IllegalArgumentException exception) {
            throw new com.ieltspath.learning.application.shared.exception.LearningRequestException(400, "INVALID_STATUS", "Trạng thái công việc không hợp lệ.");
        }
    }

    private static WorkKind parseKind(String kind) {
        if (kind == null || kind.isBlank()) return null;
        try { return WorkKind.valueOf(kind); }
        catch (IllegalArgumentException exception) {
            throw new com.ieltspath.learning.application.shared.exception.LearningRequestException(400, "INVALID_KIND", "Loại công việc không hợp lệ.");
        }
    }

    @PatchMapping("/admin/work-items/{id}")
    @PreAuthorize("hasRole('EXAMINER')")
    public WorkItem updateWorkItem(@PathVariable("id") UUID id, @RequestBody UpdateWorkItemRequest request,
                                   Authentication authentication) {
        return work.update(queues(authentication), currentUser.requireUserId(), id,
                new StaffWorkUseCase.UpdateWork(request.status(), request.action(), request.result(), request.note(),
                        request.noteVisibleToLearner()));
    }

    @PatchMapping("/admin/flags/{id}")
    @PreAuthorize("hasRole('EXAMINER')")
    public LearnerFlag reviewFlag(@PathVariable("id") UUID id, @RequestBody ReviewFlagRequest request) {
        return work.reviewFlag(currentUser.requireUserId(), id, request.status(), request.note());
    }

    /** Notes staff chose to show the learner. */
    @GetMapping("/notes")
    @PreAuthorize("hasRole('CUSTOMER')")
    public List<LearnerNote> notes() {
        return work.notesFor(currentUser.requireUserId()).stream()
                .map(item -> new LearnerNote(item.id(), item.kind().name(), item.note(), item.updatedAt())).toList();
    }

    /** The queues the caller's roles give access to. */
    private static Set<Queue> queues(Authentication authentication) {
        Set<Queue> queues = EnumSet.noneOf(Queue.class);
        for (var authority : authentication.getAuthorities()) {
            switch (authority.getAuthority()) {
                case "ROLE_EXAMINER" -> queues.add(Queue.EXAMINER);
                default -> { }
            }
        }
        return queues;
    }

    /** A work item plus {@code subject}: what the item is about, or null. */
    public record WorkItemResponse(UUID id, Queue queue, WorkKind kind, UUID subjectUserId, UUID subjectRef,
                                   String detail, WorkStatus status, UUID assigneeId, String action, String result,
                                   String note, boolean noteVisibleToLearner, java.time.Instant createdAt,
                                   java.time.Instant updatedAt, java.util.Map<String, Object> subject) {
        static WorkItemResponse from(WorkItemView view) {
            WorkItem item = view.item();
            return new WorkItemResponse(item.id(), item.queue(), item.kind(), item.subjectUserId(),
                    item.subjectRef(), item.detail(), item.status(), item.assigneeId(), item.action(), item.result(),
                    item.note(), item.noteVisibleToLearner(), item.createdAt(), item.updatedAt(), view.subject());
        }
    }

    public record WorkItemPageResponse(List<WorkItemResponse> content, int page, int size,
                                      long totalElements, int totalPages) {}

    public record UpdateWorkItemRequest(WorkStatus status, String action, String result, String note,
                                        Boolean noteVisibleToLearner) {}

    public record ReviewFlagRequest(@NotNull FlagStatus status, String note) {}

    public record LearnerNote(UUID id, String kind, String note, java.time.Instant at) {}
}
