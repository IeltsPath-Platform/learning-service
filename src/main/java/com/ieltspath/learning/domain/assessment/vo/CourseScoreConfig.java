package com.ieltspath.learning.domain.assessment.vo;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * How the course score is put together, all as fractions of 1. {@code courseId} is null for the default every course
 * without its own configuration follows. Process = {@code practiceShare} Practice + {@code practiceTestShare} milestone
 * practice tests; the total is {@code processWeight} Process + {@code midWeight} mid-course + {@code finalWeight} final.
 * A learner passes the course at {@code passThreshold}; a first topic test below {@code midRemediationBelow} asks for
 * supplementary work.
 */
public record CourseScoreConfig(UUID courseId, BigDecimal processWeight, BigDecimal midWeight, BigDecimal finalWeight,
                                BigDecimal practiceShare, BigDecimal practiceTestShare, BigDecimal passThreshold,
                                BigDecimal midRemediationBelow) {
    public CourseScoreConfig {
        requireFraction(processWeight, "Trọng số điểm quá trình");
        requireFraction(midWeight, "Trọng số bài kiểm tra giữa khóa");
        requireFraction(finalWeight, "Trọng số bài kiểm tra cuối khóa");
        requireFraction(practiceShare, "Tỷ lệ điểm luyện tập");
        requireFraction(practiceTestShare, "Tỷ lệ điểm bài kiểm tra luyện tập theo cột mốc");
        requireFraction(midRemediationBelow, "Ngưỡng yêu cầu học bổ sung sau bài kiểm tra giữa khóa");
        if (processWeight.add(midWeight).add(finalWeight).compareTo(BigDecimal.ONE) != 0) {
            throw new IllegalArgumentException(
                    "Tổng trọng số điểm quá trình, bài kiểm tra giữa khóa và bài kiểm tra cuối khóa phải bằng 1.");
        }
        if (practiceShare.add(practiceTestShare).compareTo(BigDecimal.ONE) != 0) {
            throw new IllegalArgumentException(
                    "Tổng tỷ lệ điểm luyện tập và bài kiểm tra luyện tập theo cột mốc phải bằng 1.");
        }
        if (passThreshold == null || passThreshold.signum() <= 0 || passThreshold.compareTo(BigDecimal.ONE) > 0) {
            throw new IllegalArgumentException("Ngưỡng đạt khóa học phải lớn hơn 0 và không vượt quá 1.");
        }
    }

    private static void requireFraction(BigDecimal value, String label) {
        if (value == null || value.signum() < 0 || value.compareTo(BigDecimal.ONE) > 0) {
            throw new IllegalArgumentException(label + " phải nằm trong khoảng từ 0 đến 1.");
        }
    }

    public CourseScoreConfig forCourse(UUID course) {
        return new CourseScoreConfig(course, processWeight, midWeight, finalWeight, practiceShare, practiceTestShare,
                passThreshold, midRemediationBelow);
    }
}
