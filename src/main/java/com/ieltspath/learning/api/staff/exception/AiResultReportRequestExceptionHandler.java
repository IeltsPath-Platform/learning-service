package com.ieltspath.learning.api.staff.exception;

import com.ieltspath.commonsecurity.error.VietnameseErrorMessages;
import com.ieltspath.learning.api.staff.controller.AiResultReportAdminController;
import com.ieltspath.learning.api.staff.controller.AiResultReportController;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import com.ieltspath.learning.api.shared.exception.ErrorResponse;
import com.ieltspath.learning.api.shared.exception.GlobalExceptionHandler;

/**
 * A request to the AI result report endpoints that fails validation (an unknown type or reason, a note too long, no note
 * for the reason {@code OTHER}, a malformed id) is a {@code 400} with a Vietnamese message, as
 * {@code ai-result-report-v1} says; the rest of Learning answers such requests with {@code 422}. Everything else, the
 * reports' own errors included, goes to {@link GlobalExceptionHandler}.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = {AiResultReportController.class, AiResultReportAdminController.class})
public class AiResultReportRequestExceptionHandler {
    private static final String INVALID = "Dữ liệu gửi lên không hợp lệ.";

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> invalidFields(MethodArgumentNotValidException exception, HttpServletRequest request) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (FieldError error : exception.getBindingResult().getFieldErrors()) {
            fields.putIfAbsent(error.getField(), error.getDefaultMessage());
        }
        String message = fields.values().stream().findFirst().orElse(INVALID);
        return badRequest(message, request, fields);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class})
    ResponseEntity<ErrorResponse> unreadable(Exception exception, HttpServletRequest request) {
        return badRequest(INVALID, request, null);
    }

    private static ResponseEntity<ErrorResponse> badRequest(String message, HttpServletRequest request,
                                                            Map<String, String> details) {
        HttpStatus status = HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(new ErrorResponse(LocalDateTime.now(), status.value(),
                status.getReasonPhrase(), VietnameseErrorMessages.userFacing(status.value(), message),
                request.getRequestURI(), details == null || details.isEmpty() ? null : details));
    }
}
