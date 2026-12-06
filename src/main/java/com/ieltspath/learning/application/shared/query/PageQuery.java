package com.ieltspath.learning.application.shared.query;

import com.ieltspath.learning.domain.shared.exception.InvalidDataException;

public record PageQuery(int page, int size) {
    public PageQuery {
        if (page < 0 || size < 1 || size > 100) {
            throw new InvalidDataException("Phân trang không hợp lệ");
        }
    }
}
