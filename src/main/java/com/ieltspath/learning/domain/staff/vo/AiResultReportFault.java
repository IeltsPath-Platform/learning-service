package com.ieltspath.learning.domain.staff.vo;

/** What the examiner found wrong in an AI result whose report they accepted. */
public enum AiResultReportFault {
    /** The score is wrong: the evidence it wrote is taken back and the reviews it raised are handled. */
    SCORE,
    /** The score is right; only the feedback is wrong or unsuitable. Evidence, mastery and reviews stay. */
    FEEDBACK
}
