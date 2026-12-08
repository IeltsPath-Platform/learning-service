package com.ieltspath.learning.application.mockexam.exception;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;

/** Assessment refused the start for good (limit reached, Premium test, exam not fit to take), so nothing was opened. */
public class MockStartRefusedException extends LearningRequestException {
    public MockStartRefusedException(int status, String code, String detail) {
        super(status, code, detail);
    }
}