package com.ieltspath.learning.infrastructure.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.assessment.GradingExpiryV1;
import com.ieltspath.events.messaging.MessageRetry;
import com.ieltspath.learning.application.writing.usecase.RevokeExaminerReviewUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.UUID;

/**
 * Takes back what a Writing review finished when Assessment closed it because nobody graded it (see
 * {@link RevokeExaminerReviewUseCase}). A Speaking review is not Learning's writing and is acknowledged. A payload that
 * breaks the contract is refused and dead-lettered. Any other failure is treated as temporary and goes through the shared
 * retry policy. Revoking is idempotent per essay, so a message handled twice changes nothing the second time. Logs carry
 * ids only, never the payload.
 */
@Component
public class GradingExpiryListener {
    private static final Logger log = LoggerFactory.getLogger(GradingExpiryListener.class);
    private static final String WRITING = "WRITING";

    private final ObjectMapper json;
    private final RevokeExaminerReviewUseCase revocation;
    private final MessageRetry retry;

    public GradingExpiryListener(ObjectMapper json, RevokeExaminerReviewUseCase revocation,
                                 @Qualifier(GradingExpiryMessagingConfig.RETRY) MessageRetry retry) {
        this.json = json;
        this.revocation = revocation;
        this.retry = retry;
    }

    @RabbitListener(queues = GradingExpiryMessagingConfig.QUEUE,
            containerFactory = GradingExpiryMessagingConfig.CONTAINER_FACTORY,
            autoStartup = "${learning.messaging.consumer-enabled:true}")
    public void onGradingExpiry(Message message) {
        Notice notice;
        try {
            notice = parse(message.getBody());
        } catch (IllegalArgumentException breaksContract) {
            throw new AmqpRejectAndDontRequeueException("Grading expiry event breaks the contract", breaksContract);
        }
        if (!GradingExpiryV1.EVENT_TYPE.equals(message.getMessageProperties().getReceivedRoutingKey())) {
            throw new AmqpRejectAndDontRequeueException("Grading expiry event arrived under another routing key");
        }
        if (!WRITING.equals(notice.skill())) return;
        try {
            revocation.execute(notice.learnerId(), notice.submissionId());
        } catch (RuntimeException temporary) {
            log.warn("Grading expiry will be retried: eventId={}, errorType={}", notice.eventId(),
                    temporary.getClass().getSimpleName());
            retry.retryLater(message, temporary);
        }
    }

    private record Notice(UUID eventId, UUID learnerId, UUID submissionId, String skill) { }

    private Notice parse(byte[] body) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (IOException exception) {
            throw new IllegalArgumentException("body is not JSON", exception);
        }
        if (root == null || !root.isObject()) throw new IllegalArgumentException("body is not an object");
        if (!GradingExpiryV1.EVENT_TYPE.equals(text(root, "eventType"))) {
            throw new IllegalArgumentException("unexpected eventType");
        }
        return new Notice(uuid(root, "eventId"), uuid(root, "learnerId"), uuid(root, "submissionId"),
                text(root, "skill"));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException(field + " must be text");
        }
        return value.asText();
    }

    private static UUID uuid(JsonNode node, String field) {
        try {
            return UUID.fromString(text(node, field));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(field + " must be a UUID", invalid);
        }
    }
}
