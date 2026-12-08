package com.ieltspath.learning.application.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import com.ieltspath.events.user.UserDeletedV1;
import com.ieltspath.learning.application.assessment.command.AssessmentResult;
import com.ieltspath.learning.application.assessment.port.AssessmentResultLog;
import com.ieltspath.learning.application.assessment.service.CourseOutcomeService;
import com.ieltspath.learning.application.assessment.service.PlacementAssignmentCompleter;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.mastery.service.QuestionEvents;
import com.ieltspath.learning.application.review.service.ReviewReevaluation;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.domain.assessment.repository.CourseTestAssignmentRepository;
import com.ieltspath.learning.domain.assessment.repository.LearnerPlacementRepository;
import com.ieltspath.learning.domain.assessment.repository.PracticeTestAssignmentRepository;
import com.ieltspath.learning.domain.assessment.repository.TopicTestAssignmentRepository;
import com.ieltspath.learning.domain.curriculum.repository.CourseProgressRepository;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.shared.repository.DeletedUserRepository;
import com.ieltspath.learning.infrastructure.messaging.UserDeletedListener;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.ieltspath.learning.application.assessment.usecase.ApplyAssessmentResultUseCase;
import com.ieltspath.learning.application.shared.usecase.RecordUserDeletionUseCase;

class UserDeletionLearningTest {

    @Test
    void listenerRecordsDeletionAndAcks() throws Exception {
        RecordUserDeletionUseCase recordDeletion = mock(RecordUserDeletionUseCase.class);
        ObjectMapper mapper = new ObjectMapper().registerModule(
                new SimpleModule().addSerializer(Instant.class, ToStringSerializer.instance))
                .findAndRegisterModules();
        UserDeletedListener listener = new UserDeletedListener(mapper, recordDeletion, 5);

        UUID eventId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Instant occurredAt = Instant.parse("2026-11-26T05:00:00Z");
        byte[] body = mapper.writeValueAsBytes(new UserDeletedV1(eventId, UserDeletedV1.EVENT_TYPE, occurredAt, userId));
        MessageProperties props = new MessageProperties();
        props.setDeliveryTag(7L);
        Message message = new Message(body, props);
        Channel channel = mock(Channel.class);

        listener.onMessage(message, channel);

        verify(recordDeletion).execute(eventId, userId, occurredAt);
        verify(channel).basicAck(7L, false);
    }

    @Test
    void applyAssessmentResultSkipsDeletedUserByTombstone() {
        LearnerLock lock = mock(LearnerLock.class);
        DeletedUserRepository deletedUsers = mock(DeletedUserRepository.class);
        UUID userId = UUID.randomUUID();
        when(deletedUsers.isDeleted(userId)).thenReturn(true);

        ApplyAssessmentResultUseCase useCase = new ApplyAssessmentResultUseCase(
                lock,
                mock(KnowledgeEvidenceRepository.class),
                mock(LearnerCurriculumRepository.class),
                mock(AssessmentResultLog.class),
                mock(TopicTestAssignmentRepository.class),
                mock(ReviewReevaluation.class),
                mock(LearnerPlacementRepository.class),
                mock(CourseProgressRepository.class),
                mock(CourseTestAssignmentRepository.class),
                mock(PracticeTestAssignmentRepository.class),
                mock(PlacementAssignmentCompleter.class),
                mock(QuestionEvents.class),
                mock(MasteryProfileUpdater.class),
                mock(CourseOutcomeService.class),
                mock(com.ieltspath.learning.application.writing.port.AssessmentEssayLookup.class),
                com.ieltspath.learning.application.writing.service.InMemoryCountedPrompts.counting(),
                new com.ieltspath.learning.application.mastery.service.WritingObjectiveFilter(
                        mock(com.ieltspath.learning.domain.mastery.repository.KnowledgePointCatalogRepository.class)),
                mock(com.ieltspath.learning.application.mockexam.usecase.RefundMockExamFeeUseCase.class));
        useCase.setDeletedUsers(deletedUsers);

        AssessmentResult result = new AssessmentResult(
                UUID.randomUUID(), userId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                1, "TOPIC_GATE", Instant.now(), List.of());

        useCase.execute(result);

        verify(deletedUsers).isDeleted(userId);
        verifyNoInteractions(lock);
    }

    @Test
    void workerLeavesJobIncompleteWhenStorageDeleteFailsAndMarksFailedAtMaxAttempts() {
        var repo = mock(com.ieltspath.learning.infrastructure.persistence.JdbcDeletedUserRepository.class);
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<com.ieltspath.commonstorage.ObjectStorage> provider =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        var storage = mock(com.ieltspath.commonstorage.ObjectStorage.class);
        when(provider.getIfAvailable()).thenReturn(storage);

        var settings = mock(com.ieltspath.learning.application.speaking.service.SpeakingPracticeSettings.class);
        when(settings.bucket()).thenReturn("speaking-recordings");

        var txManager = mock(org.springframework.transaction.PlatformTransactionManager.class);
        when(txManager.getTransaction(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());

        UUID eventId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID okId = UUID.randomUUID();
        UUID failId = UUID.randomUUID();
        UUID questionId = UUID.randomUUID();
        var job = new com.ieltspath.learning.infrastructure.persistence.JdbcDeletedUserRepository.Job(eventId, userId, 10);
        when(repo.claimPendingJobs(5, 300L, 10)).thenReturn(List.of(job));
        when(repo.findSpeakingRecordingsBatch(userId, 100)).thenReturn(List.of(
                new com.ieltspath.learning.infrastructure.persistence.JdbcDeletedUserRepository.SpeakingRecordingRef(okId, questionId, "practice/" + userId + "/ok.webm"),
                new com.ieltspath.learning.infrastructure.persistence.JdbcDeletedUserRepository.SpeakingRecordingRef(failId, questionId, "practice/" + userId + "/fail.webm")));
        org.mockito.Mockito.doThrow(new com.ieltspath.commonstorage.StorageException(
                "delete", com.ieltspath.commonstorage.StorageException.Reason.NOT_FOUND, 404, false, "ref1"))
                .when(storage).delete("speaking-recordings", "practice/" + userId + "/ok.webm");
        org.mockito.Mockito.doThrow(new com.ieltspath.commonstorage.StorageException(
                "delete", com.ieltspath.commonstorage.StorageException.Reason.UNAVAILABLE, 503, true, "ref2"))
                .when(storage).delete("speaking-recordings", "practice/" + userId + "/fail.webm");

        var worker = new com.ieltspath.learning.infrastructure.scheduler.UserDeletionJobWorker(
                repo, provider, settings, txManager, 300L, 10);
        worker.processPending();

        verify(repo).deleteSpeakingRecordings(List.of(
                new com.ieltspath.learning.infrastructure.persistence.JdbcDeletedUserRepository.SpeakingRecordingRef(okId, questionId, "practice/" + userId + "/ok.webm")));
        verify(repo, org.mockito.Mockito.never()).markJobDone(eventId);
        verify(repo).markJobFailed(eventId, "IllegalStateException");
    }
}
