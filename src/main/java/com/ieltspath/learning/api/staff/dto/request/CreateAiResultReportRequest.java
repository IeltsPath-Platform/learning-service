package com.ieltspath.learning.api.staff.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/** {@code note} is optional, up to 1000 characters, and required when the reason is {@code OTHER}. */
public record CreateAiResultReportRequest(
        @NotNull(message = "Vui lòng chọn loại kết quả cần báo cáo.") AiResultSubjectType subjectType,
        @NotNull(message = "Vui lòng chọn kết quả cần báo cáo.") UUID subjectId,
        @NotNull(message = "Vui lòng chọn lý do báo cáo.") AiResultReportReason reason,
        @Size(max = 1000, message = "Ghi chú không được dài quá 1000 ký tự.") String note) {

    @JsonIgnore
    @AssertTrue(message = "Vui lòng nhập ghi chú khi chọn lý do Khác.")
    public boolean isNoteGivenForOtherReason() {
        return reason != AiResultReportReason.OTHER || (note != null && !note.isBlank());
    }
}
