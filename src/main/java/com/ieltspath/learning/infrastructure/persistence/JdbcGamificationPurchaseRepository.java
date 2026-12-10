package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.domain.gamification.repository.GamificationPurchaseRepository;
import com.ieltspath.learning.domain.gamification.vo.GamificationPurchase;
import com.ieltspath.learning.domain.gamification.vo.GamificationPurchase.Kind;
import com.ieltspath.learning.domain.gamification.vo.GamificationPurchase.Status;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcGamificationPurchaseRepository implements GamificationPurchaseRepository {
    private final JdbcTemplate jdbc;

    public JdbcGamificationPurchaseRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public Optional<GamificationPurchase> findByRequestId(UUID requestId) {
        return jdbc.query("SELECT * FROM gamification_purchases WHERE request_id = ?", this::map, requestId)
                .stream().findFirst();
    }

    @Override public Optional<GamificationPurchase> findPending(UUID userId, Kind kind) {
        return jdbc.query("SELECT * FROM gamification_purchases WHERE user_id = ? AND kind = ? AND status = 'PENDING'",
                this::map, userId, kind.name()).stream().findFirst();
    }

    @Override public GamificationPurchase createPending(GamificationPurchase purchase) {
        jdbc.update("""
                INSERT INTO gamification_purchases (id, request_id, user_id, kind, point_cost, max_hearts, status)
                VALUES (?, ?, ?, ?, ?, ?, 'PENDING') ON CONFLICT (request_id) DO NOTHING
                """, purchase.id(), purchase.requestId(), purchase.userId(), purchase.kind().name(),
                purchase.pointCost(), purchase.maxHearts());
        return findByRequestId(purchase.requestId()).orElseThrow();
    }

    @Override public void beginPayment(UUID requestId) {
        jdbc.update("""
                UPDATE gamification_purchases SET unresolved_payments = unresolved_payments + 1
                WHERE request_id = ? AND status = 'PENDING'
                """, requestId);
    }

    @Override public void complete(UUID requestId, UUID ledgerEntryId, String resultJson) {
        jdbc.update("""
                UPDATE gamification_purchases SET status = 'COMPLETED', ledger_entry_id = ?, result = CAST(? AS jsonb),
                    failure_code = NULL, unresolved_payments = 0, completed_at = clock_timestamp()
                WHERE request_id = ? AND status <> 'COMPLETED'
                """, ledgerEntryId, resultJson, requestId);
    }

    @Override public void rejectPayment(UUID requestId, String failureCode) {
        jdbc.update("""
                WITH rejected AS (
                    SELECT request_id, (? = 'REQUEST_CONFLICT' OR unresolved_payments <= 1) AS terminal
                    FROM gamification_purchases WHERE request_id = ? AND status = 'PENDING'
                )
                UPDATE gamification_purchases p SET
                    status = CASE WHEN r.terminal THEN 'DECLINED' ELSE 'PENDING' END,
                    failure_code = CASE WHEN r.terminal THEN ? ELSE NULL END,
                    completed_at = CASE WHEN r.terminal THEN clock_timestamp() ELSE NULL END,
                    unresolved_payments = CASE WHEN r.terminal THEN 0 ELSE p.unresolved_payments - 1 END
                FROM rejected r WHERE p.request_id = r.request_id
                """, failureCode, requestId, failureCode);
    }

    private GamificationPurchase map(ResultSet row, int index) throws SQLException {
        return new GamificationPurchase(row.getObject("id", UUID.class), row.getObject("request_id", UUID.class),
                row.getObject("user_id", UUID.class), Kind.valueOf(row.getString("kind")), row.getInt("point_cost"),
                row.getInt("max_hearts"), Status.valueOf(row.getString("status")), row.getString("result"),
                row.getString("failure_code"));
    }
}
