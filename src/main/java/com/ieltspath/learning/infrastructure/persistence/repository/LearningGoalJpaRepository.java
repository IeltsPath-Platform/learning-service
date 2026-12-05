package com.ieltspath.learning.infrastructure.persistence.repository;

import com.ieltspath.learning.domain.study.vo.GoalStatus;
import com.ieltspath.learning.infrastructure.persistence.entity.LearningGoalJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LearningGoalJpaRepository extends JpaRepository<LearningGoalJpaEntity, UUID> {
    List<LearningGoalJpaEntity> findByUserId(UUID userId);
    List<LearningGoalJpaEntity> findAllByUserIdAndStatusOrderByCreatedAtDescIdDesc(UUID userId, GoalStatus status);

    @Query("""
            SELECT g.userId AS userId, g.targetBand AS targetBand FROM LearningGoalJpaEntity g
            WHERE g.status = :status AND g.userId IN :userIds
            """)
    List<TargetBandRow> findTargetBands(@Param("userIds") Collection<UUID> userIds, @Param("status") GoalStatus status);

    interface TargetBandRow {
        UUID getUserId();

        BigDecimal getTargetBand();
    }
}
