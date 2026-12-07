package com.ieltspath.learning.domain.study.repository;

import com.ieltspath.learning.domain.study.vo.ActivityCounts;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

/** Activity and retention counts over the question event log, one database query per measure. */
public interface ActivityRepository {
    /** The administrators reading these numbers are in Vietnam, so their days and weeks are Vietnam's. */
    ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    /** One row per day from {@code fromDay} to {@code toDay} inclusive; both are midnights in {@link #ZONE}. */
    List<ActivityCounts.Daily> daily(Instant fromDay, Instant toDay);

    /** Cohorts whose first-answer week starts in {@code [fromDay, toDay)}, oldest first. */
    List<ActivityCounts.Cohort> cohorts(Instant fromDay, Instant toDay);
}
