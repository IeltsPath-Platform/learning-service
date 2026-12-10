package com.ieltspath.learning.application.shared.service;

import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

@Service
public class ExaminerFallbackQuota {
    private final ExaminerFallbackRepository sends;
    private final AccessClient access;
    private final int freeLimit;
    private final int premiumLimit;
    private final ZoneId zone;
    public ExaminerFallbackQuota(ExaminerFallbackRepository sends, AccessClient access,
            @Value("${learning.examiner-fallback.daily-limit:2}") int freeLimit,
            @Value("${learning.examiner-fallback.premium-daily-limit:4}") int premiumLimit,
            @Value("${learning.writing.quota-timezone:Asia/Ho_Chi_Minh}") String zone) {
        this.sends = sends;
        this.access = access;
        this.freeLimit = freeLimit;
        this.premiumLimit = premiumLimit;
        this.zone = ZoneId.of(zone);
    }
    /** Read before entering the learner's transaction. */
    public int limit() {
        try { return access.premium() ? premiumLimit : freeLimit; }
        catch (AccessUnavailableException unavailable) { return freeLimit; }
    }
    /** Called under the learner's transaction lock. */
    public ExaminerFallbackRepository.Send reserve(UUID user, UUID id, String skill, int pointCost, int limit) {
        var previous = sends.find(id);
        if (previous.filter(ExaminerFallbackRepository.Send::open).isPresent()) return previous.get();
        LocalDate today = LocalDate.now(zone);
        if (sends.count(user, today) >= limit) throw new LearningRequestException(429, "EXAMINER_FALLBACK_LIMIT",
                "Hôm nay bạn đã gửi hết " + limit + " bài cho giáo viên. Bạn thử chấm lại bằng AI hoặc gửi vào ngày mai.");
        var send = new ExaminerFallbackRepository.Send(id, user, skill, today, pointCost,
                previous.map(value -> value.generation() + 1).orElse(1), null, null, null, false, null);
        sends.insert(send);
        return send;
    }
    public int remaining(UUID user, int limit) { return Math.max(0, limit - sends.count(user, LocalDate.now(zone))); }
    public static LearningRequestException notAllowed() {
        return new LearningRequestException(409, "EXAMINER_FALLBACK_NOT_ALLOWED", "Bài này không gửi giáo viên chấm được.");
    }
    public static LearningRequestException unavailable() {
        return new LearningRequestException(503, "EXAMINER_FALLBACK_UNAVAILABLE", "Chưa gửi được bài cho giáo viên. Bạn thử lại sau.");
    }
}
