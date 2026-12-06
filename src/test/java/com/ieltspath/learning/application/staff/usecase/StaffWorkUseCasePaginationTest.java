package com.ieltspath.learning.application.staff.usecase;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.staff.service.WorkItemSubjectResolver;
import com.ieltspath.learning.application.staff.service.WorkItemSync;
import com.ieltspath.learning.domain.staff.repository.StaffInsightRepository;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.Queue;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkKind;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.UUID;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StaffWorkUseCasePaginationTest {
    private final StaffInsightRepository repository = mock(StaffInsightRepository.class);
    private final WorkItemSync sync = mock(WorkItemSync.class);
    private final WorkItemSubjectResolver subjects = mock(WorkItemSubjectResolver.class);
    private final StaffWorkUseCase useCase = new StaffWorkUseCase(repository, sync, subjects);

    @Test
    void appliesActiveFilterAndReturnsPageTotals() {
        when(repository.countWorkItems(EnumSet.of(Queue.EXAMINER), null, WorkKind.LEARNER_FLAG, true))
                .thenReturn(51L);
        when(repository.workItems(EnumSet.of(Queue.EXAMINER), null, WorkKind.LEARNER_FLAG, true, 25, 25))
                .thenReturn(List.of());
        when(subjects.resolve(List.of())).thenReturn(Map.of());

        var result = useCase.listPageWithSubjects(EnumSet.of(Queue.EXAMINER), null, null,
                WorkKind.LEARNER_FLAG, true, 1, 25);

        assertEquals(1, result.page());
        assertEquals(25, result.size());
        assertEquals(51, result.totalElements());
        assertEquals(3, result.totalPages());
        verify(sync).sync();
    }

    @Test
    void anAiResultReportCannotBeMarkedDoneWithoutDecidingIt() {
        UUID id = UUID.randomUUID();
        var item = new com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkItem(id, Queue.EXAMINER,
                WorkKind.AI_RESULT_REPORT, UUID.randomUUID(), UUID.randomUUID(), "{}",
                com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkStatus.OPEN, null, null, null, null, false,
                java.time.Instant.now(), java.time.Instant.now());
        when(repository.findWorkItem(id)).thenReturn(java.util.Optional.of(item));

        LearningRequestException error = assertThrows(LearningRequestException.class, () -> useCase.update(
                EnumSet.of(Queue.EXAMINER), UUID.randomUUID(), id, new StaffWorkUseCase.UpdateWork(
                        com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkStatus.DONE, null, null, null, null)));

        assertEquals(409, error.getStatus());
        assertEquals("AI_RESULT_REPORT_NOT_DECIDED", error.getCode());
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.never()).updateWorkItem(any(), any(), any(), any(),
                any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void anAiResultReportCanBeTakenByAnExaminer() {
        UUID id = UUID.randomUUID();
        var item = new com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkItem(id, Queue.EXAMINER,
                WorkKind.AI_RESULT_REPORT, UUID.randomUUID(), UUID.randomUUID(), "{}",
                com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkStatus.OPEN, null, null, null, null, false,
                java.time.Instant.now(), java.time.Instant.now());
        when(repository.findWorkItem(id)).thenReturn(java.util.Optional.of(item));
        UUID examiner = UUID.randomUUID();

        useCase.update(EnumSet.of(Queue.EXAMINER), examiner, id, new StaffWorkUseCase.UpdateWork(
                com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkStatus.IN_PROGRESS, null, null, null, null));

        verify(repository).updateWorkItem(id, com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkStatus.IN_PROGRESS,
                examiner, null, null, null, false);
    }

    @Test
    void rejectsOutOfRangePageParametersWithVietnameseMessage() {
        LearningRequestException error = assertThrows(LearningRequestException.class,
                () -> useCase.listPageWithSubjects(EnumSet.of(Queue.EXAMINER), null, null, null,
                        false, -1, 25));
        assertEquals(400, error.getStatus());
        assertEquals("Thông số phân trang không hợp lệ.", error.getMessage());
    }
}
