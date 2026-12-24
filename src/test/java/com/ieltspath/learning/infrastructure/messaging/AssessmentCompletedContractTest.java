package com.ieltspath.learning.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.ieltspath.events.assessment.AssessmentCompletedV2;
import com.ieltspath.learning.application.assessment.command.AssessmentResult;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AssessmentCompletedContractTest {
    @Test
    void parsesTheSharedProducerRecordWithoutChangingTheConsumerParser() throws Exception {
        ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        UUID eventId = UUID.randomUUID(), user = UUID.randomUUID(), pkg = UUID.randomUUID(),
                attempt = UUID.randomUUID(), result = UUID.randomUUID(), question = UUID.randomUUID(),
                item = UUID.randomUUID(), kp = UUID.randomUUID(), essay = UUID.randomUUID(), essayQuestion = UUID.randomUUID();
        Instant at = Instant.parse("2026-10-01T09:10:00Z");
        var record = new AssessmentCompletedV2(eventId, AssessmentCompletedV2.EVENT_TYPE, at,
                AssessmentCompletedV2.SOURCE, new AssessmentCompletedV2.Data(user, null, pkg, attempt, result, 2,
                "TOPIC_GATE", "COMPLETED", at, new BigDecimal("6.5"), List.of(
                new AssessmentCompletedV2.ItemResult(item, question, false, BigDecimal.ZERO, BigDecimal.ONE,
                        List.of(new AssessmentCompletedV2.KnowledgePointMapping(kp, BigDecimal.ONE, "FAIL", "PARAPHRASE_TRAP")),
                        4200L, "PARAPHRASE_TRAP"),
                new AssessmentCompletedV2.ItemResult(essay, essayQuestion, null, BigDecimal.ONE, BigDecimal.TEN, List.of()))));

        AssessmentResult parsed = new AssessmentCompletedParser(json).parse(json.writeValueAsBytes(record));

        assertEquals(new AssessmentResult(eventId, user, pkg, attempt, result, 2, "TOPIC_GATE", at, List.of(
                new AssessmentResult.ItemResult(item, question, false, BigDecimal.ZERO, BigDecimal.ONE,
                        List.of(new AssessmentResult.KnowledgePointJudgment(kp, "FAIL")), 4200L, "PARAPHRASE_TRAP"),
                new AssessmentResult.ItemResult(essay, essayQuestion, null, BigDecimal.ONE, BigDecimal.TEN, List.of())),
                new BigDecimal("6.5")), parsed);
        assertEquals(false, parsed.partial());
    }

    @Test
    void aMockExamThatCouldNotBeFullyGradedIsReadAsPartialAndAnOlderPayloadAsComplete() throws Exception {
        ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        Instant at = Instant.parse("2026-12-07T09:10:00Z");
        UUID user = UUID.randomUUID(), attempt = UUID.randomUUID();
        var partial = new AssessmentCompletedV2(UUID.randomUUID(), AssessmentCompletedV2.EVENT_TYPE, at,
                AssessmentCompletedV2.SOURCE, new AssessmentCompletedV2.Data(user, null, UUID.randomUUID(), attempt,
                UUID.randomUUID(), 1, "MOCK", "COMPLETED", at, null, List.of(), Boolean.TRUE));
        var whole = new AssessmentCompletedV2(UUID.randomUUID(), AssessmentCompletedV2.EVENT_TYPE, at,
                AssessmentCompletedV2.SOURCE, new AssessmentCompletedV2.Data(user, null, UUID.randomUUID(), attempt,
                UUID.randomUUID(), 1, "MOCK", "COMPLETED", at, new BigDecimal("6.5"), List.of()));
        var parser = new AssessmentCompletedParser(json);

        assertEquals(true, parser.parse(json.writeValueAsBytes(partial)).partial());
        assertEquals(false, parser.parse(json.writeValueAsBytes(whole)).partial());
        // The field is left out of the payload unless it is true, so other consumers see the payload they always did.
        assertEquals(false, json.readTree(json.writeValueAsBytes(whole)).get("data").has("partial"));
    }

    @Test
    void anEssaySentToTheAiIsReadAsOneAndAnItemWithoutTheFieldIsNot() throws Exception {
        ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        Instant at = Instant.parse("2026-12-24T09:10:00Z");
        var event = new AssessmentCompletedV2(UUID.randomUUID(), AssessmentCompletedV2.EVENT_TYPE, at,
                AssessmentCompletedV2.SOURCE, new AssessmentCompletedV2.Data(UUID.randomUUID(), null, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), 1, "TOPIC_GATE", "COMPLETED", at, null, List.of(
                new AssessmentCompletedV2.ItemResult(UUID.randomUUID(), UUID.randomUUID(), true, BigDecimal.ONE,
                        BigDecimal.ONE, List.of(), null, null, true),
                new AssessmentCompletedV2.ItemResult(UUID.randomUUID(), UUID.randomUUID(), true, BigDecimal.ONE,
                        BigDecimal.ONE, List.of(), null, null))));

        var items = new AssessmentCompletedParser(json).parse(json.writeValueAsBytes(event)).items();

        assertEquals(List.of(true, false), items.stream().map(AssessmentResult.ItemResult::essaySentToAi).toList());
    }

    @Test
    void theSubmissionTimeIsReadWhenSentAndAbsentOnOlderPayloads() throws Exception {
        ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        Instant at = Instant.parse("2026-12-14T09:10:00Z");
        Instant submitted = at.minusSeconds(900);
        var sent = new AssessmentCompletedV2(UUID.randomUUID(), AssessmentCompletedV2.EVENT_TYPE, at,
                AssessmentCompletedV2.SOURCE, new AssessmentCompletedV2.Data(UUID.randomUUID(), null, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), 1, "PLACEMENT", "COMPLETED", at, new BigDecimal("4.5"), List.of(),
                null, submitted));
        var older = new AssessmentCompletedV2(UUID.randomUUID(), AssessmentCompletedV2.EVENT_TYPE, at,
                AssessmentCompletedV2.SOURCE, new AssessmentCompletedV2.Data(UUID.randomUUID(), null, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), 1, "PLACEMENT", "COMPLETED", at, new BigDecimal("4.5"), List.of()));
        var parser = new AssessmentCompletedParser(json);

        assertEquals(submitted, parser.parse(json.writeValueAsBytes(sent)).submittedAt());
        assertEquals(null, parser.parse(json.writeValueAsBytes(older)).submittedAt());
        assertEquals(false, json.readTree(json.writeValueAsBytes(older)).get("data").has("submitted_at"));
    }
}
