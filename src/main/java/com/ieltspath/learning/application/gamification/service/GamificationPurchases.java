package com.ieltspath.learning.application.gamification.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.InsufficientPointsException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.domain.gamification.repository.GamificationPurchaseRepository;
import com.ieltspath.learning.domain.gamification.vo.GamificationPurchase;
import com.ieltspath.learning.domain.gamification.vo.GamificationPurchase.Kind;
import com.ieltspath.learning.domain.gamification.vo.GamificationPurchase.Status;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/** Commits the purchase intent before payment and the benefit together with its replayable result. */
@Service
public class GamificationPurchases {
    public record Quote(int pointCost, int maxHearts) {}
    private final GamificationPurchaseRepository purchases;
    private final LearnerLock lock;
    private final AccessClient access;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;

    public GamificationPurchases(GamificationPurchaseRepository purchases, LearnerLock lock, AccessClient access,
                                 ObjectMapper json, PlatformTransactionManager transactionManager) {
        this.purchases = purchases;
        this.lock = lock;
        this.access = access;
        this.json = json;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public <T> T execute(UUID userId, UUID requestId, Kind kind, Supplier<Quote> quote,
                         Function<GamificationPurchase, T> apply, Class<T> resultType) {
        GamificationPurchase purchase = transaction.execute(status -> {
            lock.lock(userId);
            var existing = purchases.findByRequestId(requestId);
            if (existing.isPresent()) return requireOwner(existing.get(), userId, kind);
            if (purchases.findPending(userId, kind).isPresent()) {
                throw new LearningRequestException(409, "PURCHASE_IN_PROGRESS",
                        "Yêu cầu mua trước đang được xử lý. Vui lòng tải lại trạng thái và thử lại.");
            }
            Quote priced = quote.get();
            return requireOwner(purchases.createPending(new GamificationPurchase(UUID.randomUUID(), requestId,
                    userId, kind, priced.pointCost(), priced.maxHearts(), Status.PENDING, null, null)), userId, kind);
        });
        return settle(purchase, apply, resultType);
    }

    /** A state read also recovers a payment whose response or local completion was interrupted. */
    public <T> void reconcile(UUID userId, Kind kind, Function<GamificationPurchase, T> apply, Class<T> resultType) {
        purchases.findPending(userId, kind).ifPresent(purchase -> {
            try {
                settle(purchase, apply, resultType);
            } catch (AccessUnavailableException | InsufficientPointsException | LearningRequestException unavailable) {
                // A state read remains available; ambiguous payments keep their durable intent for another attempt.
            }
        });
    }

    private <T> T settle(GamificationPurchase purchase, Function<GamificationPurchase, T> apply, Class<T> resultType) {
        if (purchase.status() == Status.COMPLETED) return decode(purchase, resultType);
        if (purchase.status() == Status.DECLINED) throw declined(purchase.failureCode());
        // An unresolved attempt survives timeouts and process interruption; a racing rejection cannot discard it.
        GamificationPurchase attempt = transaction.execute(status -> {
            lock.lock(purchase.userId());
            var current = purchases.findByRequestId(purchase.requestId()).orElseThrow();
            if (current.status() == Status.PENDING) purchases.beginPayment(current.requestId());
            return current;
        });
        if (attempt.status() == Status.COMPLETED) return decode(attempt, resultType);
        if (attempt.status() == Status.DECLINED) throw declined(attempt.failureCode());
        final UUID ledger;
        try {
            // The server-owned reference rejects old raw-key receipts that predate the durable purchase record.
            ledger = access.debit(purchase.userId(), purchase.pointCost(), purchase.kind().name(), purchase.id(),
                    purchase.requestId().toString(), purchase.kind() == Kind.HEART_REFILL ? "Hồi tim" : "Đóng băng streak");
        } catch (InsufficientPointsException insufficient) {
            return declinedOrCompleted(purchase, "INSUFFICIENT_POINTS", resultType);
        } catch (AccessUnavailableException unavailable) {
            if (!Integer.valueOf(409).equals(unavailable.status())) throw unavailable;
            return declinedOrCompleted(purchase, "REQUEST_CONFLICT", resultType);
        }
        if (ledger == null) throw new AccessUnavailableException(null);
        return transaction.execute(status -> {
            lock.lock(purchase.userId());
            GamificationPurchase current = purchases.findByRequestId(purchase.requestId()).orElseThrow();
            if (current.status() == Status.COMPLETED) return decode(current, resultType);
            // A confirmed debit takes precedence over a concurrent insufficient-balance response.
            T result = apply.apply(current);
            try {
                purchases.complete(current.requestId(), ledger, json.writeValueAsString(result));
            } catch (JsonProcessingException invalid) {
                throw new IllegalStateException("Không lưu được kết quả mua.", invalid);
            }
            return result;
        });
    }

    private <T> T declinedOrCompleted(GamificationPurchase purchase, String code, Class<T> resultType) {
        GamificationPurchase current = transaction.execute(status -> {
            lock.lock(purchase.userId());
            purchases.rejectPayment(purchase.requestId(), code);
            return purchases.findByRequestId(purchase.requestId()).orElseThrow();
        });
        if (current.status() == Status.COMPLETED) return decode(current, resultType);
        throw declined(current.status() == Status.DECLINED ? current.failureCode() : code);
    }

    private <T> T decode(GamificationPurchase purchase, Class<T> type) {
        try {
            return json.readValue(purchase.resultJson(), type);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Không đọc được kết quả mua đã lưu.", invalid);
        }
    }

    private static GamificationPurchase requireOwner(GamificationPurchase purchase, UUID userId, Kind kind) {
        if (!purchase.userId().equals(userId) || purchase.kind() != kind) throw conflict();
        return purchase;
    }

    private static RuntimeException declined(String code) {
        return "INSUFFICIENT_POINTS".equals(code) ? new InsufficientPointsException() : conflict();
    }

    private static LearningRequestException conflict() {
        return new LearningRequestException(409, "REQUEST_CONFLICT",
                "Mã yêu cầu này đã được sử dụng. Vui lòng tạo yêu cầu mới cho lần mua mới.");
    }
}
