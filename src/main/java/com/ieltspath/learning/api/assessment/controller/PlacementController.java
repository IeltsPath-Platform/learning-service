package com.ieltspath.learning.api.assessment.controller;

import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.assessment.dto.request.PlacementAssignmentRequest;
import com.ieltspath.learning.api.assessment.dto.response.PlacementAssignmentResponse;
import com.ieltspath.learning.api.assessment.dto.response.PlacementTestOptionsResponse;
import com.ieltspath.learning.api.assessment.dto.response.PlacementTestResponse;
import com.ieltspath.learning.application.assessment.usecase.AssignPlacementTestUseCase;
import com.ieltspath.learning.application.assessment.usecase.GetLegacyPlacementTestUseCase;
import com.ieltspath.learning.application.assessment.usecase.GetPlacementTestOptionsUseCase;
import com.ieltspath.learning.application.assessment.usecase.ReleasePlacementAssignmentUseCase;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.domain.assessment.vo.PlacementPool;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/learning/placement-test")
@RequiredArgsConstructor
public class PlacementController {
    private final CurrentUserProvider currentUser;
    private final GetPlacementTestOptionsUseCase options;
    private final AssignPlacementTestUseCase assignments;
    private final ReleasePlacementAssignmentUseCase release;
    private final GetLegacyPlacementTestUseCase legacyPlacementTest;

    /** Deprecated: kept for clients that predate the pools (the mobile app). The web app uses the routes below. */
    @GetMapping
    @PreAuthorize("hasRole('CUSTOMER')")
    public PlacementTestResponse legacyPlacementTest() {
        return PlacementTestResponse.from(legacyPlacementTest.execute(currentUser.requireUserId()));
    }

    @GetMapping("/options")
    @PreAuthorize("hasRole('CUSTOMER')")
    public PlacementTestOptionsResponse options() {
        return PlacementTestOptionsResponse.from(options.execute(currentUser.requireUserId()));
    }

    @PostMapping("/assignments")
    @PreAuthorize("hasRole('CUSTOMER')")
    public PlacementAssignmentResponse assign(@Valid @RequestBody PlacementAssignmentRequest request) {
        PlacementPool pool;
        try {
            pool = PlacementPool.valueOf(request.pool());
        } catch (RuntimeException exception) {
            throw new LearningRequestException(400, "INVALID_PLACEMENT_POOL", "Nhóm đề kiểm tra đầu vào không hợp lệ.");
        }
        return PlacementAssignmentResponse.from(assignments.execute(currentUser.requireUserId(), pool));
    }

    @PostMapping("/assignments/{id}/release")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<Void> release(@PathVariable UUID id) {
        release.execute(currentUser.requireUserId(), id);
        return ResponseEntity.noContent().build();
    }
}
