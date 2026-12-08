package com.ieltspath.learning.domain.curriculum.repository;

import com.ieltspath.learning.domain.curriculum.aggregate.LearnerCurriculum;

import java.util.UUID;

public interface LearnerCurriculumRepository {
    /** The learner's topics; an empty curriculum when none is stored yet. */
    LearnerCurriculum find(UUID userId);

    void save(LearnerCurriculum curriculum);

    /** Clears the stored pass of one topic ({@link #save} never clears a pass). */
    void revokePass(UUID userId, UUID topicId);

    /** Completes the score of the first counted topic test; ordinary saves keep that score immutable. */
    void updateFirstTestPercent(UUID userId, UUID topicId, double percent);
}
