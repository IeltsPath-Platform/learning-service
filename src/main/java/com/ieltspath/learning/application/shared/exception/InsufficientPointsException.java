package com.ieltspath.learning.application.shared.exception;

/** Access Service refused a debit because the learner's balance is too low. */
public class InsufficientPointsException extends RuntimeException {
    public InsufficientPointsException() {
        super("Bạn không đủ điểm để thực hiện thao tác này.");
    }
}