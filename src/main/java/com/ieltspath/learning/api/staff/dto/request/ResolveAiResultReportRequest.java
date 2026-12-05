package com.ieltspath.learning.api.staff.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ieltspath.learning.domain.staff.vo.AiResultReportDecision;
import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * {@code note} is shown to the learner. {@code fault} says what is wrong with an accepted result and is required with
 * {@code ACCEPT}; a dismissed report ignores it.
 */
public record ResolveAiResultReportRequest(
        @NotNull(message = "Vui lòng chọn chấp nhận hoặc từ chối báo cáo.") AiResultReportDecision decision,
        AiResultReportFault fault,
        @NotBlank(message = "Vui lòng nhập ghi chú gửi tới học viên.")
        @Size(max = 1000, message = "Ghi chú không được dài quá 1000 ký tự.") String note) {

    @JsonIgnore
    @AssertTrue(message = "Vui lòng chọn lỗi của AI: điểm số hoặc nhận xét.")
    public boolean isFaultGivenForAccept() {
        return decision != AiResultReportDecision.ACCEPT || fault != null;
    }
}
