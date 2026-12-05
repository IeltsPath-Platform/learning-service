package com.ieltspath.learning.domain.staff.vo;

/** What kind of AI grading result a report is about; the subject id is read according to the kind. */
public enum AiResultSubjectType {
    /** A lesson essay, revision, Practice essay or free essay: {@code lesson_writing_submissions.id}. */
    WRITING_SUBMISSION,
    /** A free or Practice Speaking submission: {@code speaking_submissions.id}. */
    SPEAKING_SUBMISSION,
    /** An essay Learning graded for an Assessment test: the attempt item id. */
    ASSESSMENT_ESSAY,
    /** The Speaking part of a placement test Learning graded for Assessment: the placement attempt id. */
    PLACEMENT_SPEAKING
}
