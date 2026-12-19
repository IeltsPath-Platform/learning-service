package com.ieltspath.learning.infrastructure.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.speaking.exception.SpeechUnavailableException;
import com.ieltspath.learning.application.speaking.port.SpeechAnalysisClient;
import com.ieltspath.learning.application.speaking.service.SpeakingGrader;
import com.ieltspath.learning.application.speaking.service.SpeakingGradingInput;
import com.ieltspath.learning.application.speaking.service.SpeakingPracticeSettings;
import com.ieltspath.learning.application.speaking.service.SpeakingResultAssembler;
import com.ieltspath.learning.domain.speaking.vo.SpeechAnalysis;
import com.ieltspath.learning.domain.speaking.vo.SpeechSegment;
import com.ieltspath.learning.domain.speaking.vo.SpokenWord;
import com.ieltspath.commonstorage.ObjectStorage;
import com.ieltspath.commonstorage.StorageException;
import com.ieltspath.events.assessment.SpeakingGradingRequestedV1;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PlacementSpeakingGradingJobTest {
    @Test
    void silentRecordingsFinishWithoutCallingTheLlmOrRetrying() throws Exception {
        var jobs=mock(PlacementSpeakingJobStore.class);
        var storage=mock(ObjectStorage.class);
        var speech=mock(SpeechAnalysisClient.class);
        var content=mock(LearningContentClient.class);
        var grader=mock(SpeakingGrader.class);
        var settings=settings();
        when(speech.available()).thenReturn(true);
        when(grader.available()).thenReturn(true);
        when(speech.analyze(any(),isNull())).thenReturn(new com.ieltspath.learning.domain.speaking.vo.SpeechAnalysis(List.of()));
        UUID eventId=UUID.randomUUID();
        var request=new SpeakingGradingRequestedV1(eventId,SpeakingGradingRequestedV1.EVENT_TYPE,Instant.now(),
                SpeakingGradingRequestedV1.SOURCE,new SpeakingGradingRequestedV1.Data(UUID.randomUUID(),UUID.randomUUID(),
                List.of(new SpeakingGradingRequestedV1.Item(UUID.randomUUID(),1,1,"Question","recording.wav"))));
        ObjectMapper json=new ObjectMapper().registerModule(new JavaTimeModule());
        when(jobs.claimDue(eq(5),eq(3),any(),any())).thenReturn(List.of(new PlacementSpeakingJobStore.Job(eventId,
                request.data().attemptId(),request.data().userId(),json.writeValueAsString(request),1,"correlation",null)));
        new PlacementSpeakingGradingJob(jobs,storage,speech,content,grader,settings,json,3,5,30).poll();
        verify(jobs).complete(eq(eventId),eq("FAILED"),eq("NO_SPEECH"),isNull(),argThat(event -> event.payload().contains("NO_SPEECH")));
        verify(grader,never()).prepare(any(),any());
        verify(grader,never()).grade(any(),any());
        verify(jobs,never()).retry(any(),any(),any());
    }

    @Test
    void gradingFailureAfterFinalAttemptPublishesFailedCompletion() throws Exception {
        var jobs=mock(PlacementSpeakingJobStore.class);
        var storage=mock(ObjectStorage.class);
        var speech=mock(SpeechAnalysisClient.class);
        var content=mock(LearningContentClient.class);
        var grader=mock(SpeakingGrader.class);
        var settings=settings();
        when(settings.staleAfterSeconds()).thenReturn(300);
        when(speech.available()).thenReturn(true);
        when(grader.available()).thenReturn(true);
        when(content.getActiveRubric("SPEAKING")).thenThrow(new IllegalStateException("rubric unavailable"));
        UUID attemptId=UUID.randomUUID(); UUID userId=UUID.randomUUID(); UUID eventId=UUID.randomUUID();
        var request=new SpeakingGradingRequestedV1(eventId,SpeakingGradingRequestedV1.EVENT_TYPE,Instant.now(),
                SpeakingGradingRequestedV1.SOURCE,new SpeakingGradingRequestedV1.Data(attemptId,userId,List.of()));
        ObjectMapper json=new ObjectMapper().registerModule(new JavaTimeModule());
        when(jobs.claimDue(eq(5),eq(3),any(),any())).thenReturn(List.of(new PlacementSpeakingJobStore.Job(eventId,
                attemptId,userId,json.writeValueAsString(request),3,"correlation",null)));
        var job=new PlacementSpeakingGradingJob(jobs,storage,speech,content,grader,settings,json,3,5,30);

        job.poll();

        verify(jobs).complete(eq(eventId),eq("FAILED"),eq("GRADING_FAILED"),isNull(),argThat(event ->
                event.eventType().equals("SpeakingGradingCompleted.v1") && event.payload().contains("GRADING_FAILED")));
        verifyNoInteractions(storage);
        verify(grader,never()).prepare(any(),any());
        verify(grader,never()).grade(any(),any());
        verify(jobs,never()).retry(any(),any(),any());
    }

    /** The grader answers with the learner view under "display", as it does for practice. */
    @Test
    void gradedSectionPublishesTheMeanBandAndKeepsTheLearnerView() throws Exception {
        var jobs=mock(PlacementSpeakingJobStore.class);
        var storage=mock(ObjectStorage.class);
        var speech=mock(SpeechAnalysisClient.class);
        var content=mock(LearningContentClient.class);
        var grader=mock(SpeakingGrader.class);
        var settings=settings();
        when(speech.available()).thenReturn(true);
        when(grader.available()).thenReturn(true);
        when(content.getActiveRubric("SPEAKING")).thenReturn(mock(LearningContentClient.Rubric.class));
        java.util.Map<String,Object> display=new java.util.LinkedHashMap<>();
        display.put("overallBand",null);
        display.put("summary","Clear but short.");
        display.put("criteria",java.util.stream.Stream.of("FC","LR","GRA","PR")
                .map(code -> java.util.Map.of("code",code,"band",new java.math.BigDecimal(code.equals("PR")?"7":"6"))).toList());
        when(grader.grade(any(),any())).thenReturn(new SpeakingResultAssembler.Assembled(
                java.util.Map.of("display",display,"signals",java.util.Map.of()),null));
        UUID eventId=UUID.randomUUID();
        var request=new SpeakingGradingRequestedV1(eventId,SpeakingGradingRequestedV1.EVENT_TYPE,Instant.now(),
                SpeakingGradingRequestedV1.SOURCE,new SpeakingGradingRequestedV1.Data(UUID.randomUUID(),UUID.randomUUID(),List.of()));
        ObjectMapper json=new ObjectMapper().registerModule(new JavaTimeModule());
        when(jobs.claimDue(eq(5),eq(3),any(),any())).thenReturn(List.of(new PlacementSpeakingJobStore.Job(eventId,
                request.data().attemptId(),request.data().userId(),json.writeValueAsString(request),1,"correlation",null)));

        new PlacementSpeakingGradingJob(jobs,storage,speech,content,grader,settings,json,3,5,30).poll();

        verify(jobs).complete(eq(eventId),eq("GRADED"),isNull(),
                argThat(result -> result.contains("\"overallBand\":6.5") && result.contains("Clear but short.")),
                argThat(event -> event.payload().contains("6.5") && event.payload().contains("\"PR\"")));
        verify(jobs,never()).retry(any(),any(),any());
    }

    @Test
    void unavailableSpeechOrLlmTerminatesAsFailedWithoutCallingGraderOrChargingPractice() throws Exception {
        var jobs=mock(PlacementSpeakingJobStore.class);
        var storage=mock(ObjectStorage.class);
        var speech=mock(SpeechAnalysisClient.class);
        var content=mock(LearningContentClient.class);
        var grader=mock(SpeakingGrader.class);
        var settings=settings();
        when(settings.staleAfterSeconds()).thenReturn(300);
        UUID attemptId=UUID.randomUUID(); UUID userId=UUID.randomUUID(); UUID itemId=UUID.randomUUID(); UUID eventId=UUID.randomUUID();
        var request=new SpeakingGradingRequestedV1(eventId,SpeakingGradingRequestedV1.EVENT_TYPE,Instant.now(),
                SpeakingGradingRequestedV1.SOURCE,new SpeakingGradingRequestedV1.Data(attemptId,userId,
                List.of(new SpeakingGradingRequestedV1.Item(itemId,1,1,"Question","speaking/"+userId+"/recording.wav"))));
        ObjectMapper json=new ObjectMapper().registerModule(new JavaTimeModule());
        when(jobs.claimDue(eq(5),eq(3),any(),any())).thenReturn(List.of(new PlacementSpeakingJobStore.Job(eventId,
                attemptId,userId,json.writeValueAsString(request),3,"correlation",null)));
        when(speech.available()).thenReturn(false);
        var job=new PlacementSpeakingGradingJob(jobs,storage,speech,content,grader,settings,json,3,5,30);

        job.poll();

        verify(jobs).complete(eq(eventId),eq("FAILED"),eq("NOT_CONFIGURED"),isNull(),argThat(event ->
                event.eventType().equals("SpeakingGradingCompleted.v1") && event.payload().contains("NOT_CONFIGURED")));
        verifyNoInteractions(storage,content,grader);
        verify(jobs,never()).retry(any(),any(),any());
    }

    @Test
    void aStorageOutageGoesToAnExaminerWhileARecordingThatIsGoneHasNoScore() throws Exception {
        assertStorageFailure(StorageException.Reason.UNAVAILABLE, false, "GRADING_FAILED");
        // A wrong key or bucket also answers 404; the recording is only gone once the storage confirms it.
        assertStorageFailure(StorageException.Reason.NOT_FOUND, true, "GRADING_FAILED");
        assertStorageFailure(StorageException.Reason.NOT_FOUND, false, "RECORDING_UNAVAILABLE");
    }

    private void assertStorageFailure(StorageException.Reason reason, boolean exists, String expected) throws Exception {
        var jobs=mock(PlacementSpeakingJobStore.class);
        var storage=mock(ObjectStorage.class);
        var speech=mock(SpeechAnalysisClient.class);
        var grader=mock(SpeakingGrader.class);
        var settings=settings();
        when(settings.bucket()).thenReturn("speaking-recordings");
        when(speech.available()).thenReturn(true);
        when(grader.available()).thenReturn(true);
        when(storage.download(any(),any())).thenThrow(new StorageException("download",reason,0,false,"-"));
        when(storage.exists(any(),any())).thenReturn(exists);
        UUID eventId=UUID.randomUUID();
        var request=new SpeakingGradingRequestedV1(eventId,SpeakingGradingRequestedV1.EVENT_TYPE,Instant.now(),
                SpeakingGradingRequestedV1.SOURCE,new SpeakingGradingRequestedV1.Data(UUID.randomUUID(),UUID.randomUUID(),
                List.of(new SpeakingGradingRequestedV1.Item(UUID.randomUUID(),1,1,"Question","recording.wav"))));
        ObjectMapper json=new ObjectMapper().registerModule(new JavaTimeModule());
        when(jobs.claimDue(eq(5),eq(3),any(),any())).thenReturn(List.of(new PlacementSpeakingJobStore.Job(eventId,
                request.data().attemptId(),request.data().userId(),json.writeValueAsString(request),3,"correlation",null)));

        new PlacementSpeakingGradingJob(jobs,storage,speech,mock(LearningContentClient.class),grader,settings,json,3,5,30)
                .poll();

        verify(jobs).complete(eq(eventId),eq("FAILED"),eq(expected),isNull(),any());
    }

    @Test
    void recordingsAreAnalysedAtTheSameTimeAndKeepTheOrderOfTheQuestions() throws Exception {
        var run=new Run(3);
        var secondIsDone=new CountDownLatch(1);
        // The first recording can only finish after the second, which is impossible one after the other.
        when(run.speech.analyze(any(),isNull())).thenAnswer(call -> {
            String file=new String(call.getArgument(0,byte[].class));
            if(file.equals("1.wav"))assertTrue(secondIsDone.await(10,TimeUnit.SECONDS));
            if(file.equals("2.wav"))secondIsDone.countDown();
            return spoken(file);
        });

        run.poll(1);

        var input=ArgumentCaptor.forClass(SpeakingGradingInput.class);
        verify(run.grader).prepare(any(),input.capture());
        assertEquals(List.of("1:1.wav","2:2.wav","3:3.wav"),input.getValue().answers().stream()
                .map(answer -> answer.questionNo()+":"+answer.analysis().segments().getFirst().text()).toList());
    }

    @Test
    void noMoreRecordingsThanConfiguredAreAnalysedAtOnce() throws Exception {
        var run=new Run(8);
        var running=new AtomicInteger();
        var most=new AtomicInteger();
        when(run.speech.analyze(any(),isNull())).thenAnswer(call -> {
            most.accumulateAndGet(running.incrementAndGet(),Math::max);
            Thread.sleep(20);
            running.decrementAndGet();
            return new SpeechAnalysis(List.of());
        });

        run.poll(1);

        verify(run.speech,times(8)).analyze(any(),isNull());
        assertTrue(most.get()<=2,"at once: "+most.get());
        verify(run.jobs).complete(any(),eq("FAILED"),eq("NO_SPEECH"),isNull(),any());
    }

    @Test
    void aFailureInOneRecordingKeepsItsOwnCodeAndTheOthersAreWaitedFor() throws Exception {
        var speechDown=new Run(3);
        when(speechDown.speech.analyze(any(),isNull())).thenAnswer(call -> {
            if(new String(call.getArgument(0,byte[].class)).equals("2.wav"))
                throw new SpeechUnavailableException("SPEECH_TIMEOUT",true);
            return spoken("words");
        });
        speechDown.poll(3);
        verify(speechDown.jobs).complete(any(),eq("FAILED"),eq("SPEECH_FAILED"),isNull(),any());
        verify(speechDown.speech,times(3)).analyze(any(),isNull());
        verify(speechDown.grader,never()).grade(any(),any());

        var gone=new Run(3);
        when(gone.speech.analyze(any(),isNull())).thenReturn(spoken("words"));
        doThrow(new StorageException("download",StorageException.Reason.NOT_FOUND,0,false,"-"))
                .when(gone.storage).download(any(),eq("2.wav"));
        gone.poll(3);
        verify(gone.jobs).complete(any(),eq("FAILED"),eq("RECORDING_UNAVAILABLE"),isNull(),any());
    }

    private static SpeechAnalysis spoken(String text) {
        return new SpeechAnalysis(List.of(new SpeechSegment(text,90,90,null,100,90,0.95,
                List.of(new SpokenWord(text,0,300,90,"None")))));
    }

    private static SpeakingPracticeSettings settings() {
        var settings=mock(SpeakingPracticeSettings.class);
        when(settings.analysisParallelism()).thenReturn(2);
        return settings;
    }

    /** One job whose recordings are named 1.wav, 2.wav...; the content of each file is its name. */
    private static final class Run {
        final PlacementSpeakingJobStore jobs=mock(PlacementSpeakingJobStore.class);
        final ObjectStorage storage=mock(ObjectStorage.class);
        final SpeechAnalysisClient speech=mock(SpeechAnalysisClient.class);
        final SpeakingGrader grader=mock(SpeakingGrader.class);
        private final List<SpeakingGradingRequestedV1.Item> items;

        Run(int recordings) {
            items=IntStream.rangeClosed(1,recordings).mapToObj(number -> new SpeakingGradingRequestedV1.Item(
                    UUID.randomUUID(),1,number,"Question "+number,number+".wav")).toList();
            when(speech.available()).thenReturn(true);
            when(grader.available()).thenReturn(true);
            when(storage.download(any(),any())).thenAnswer(call -> call.getArgument(1,String.class).getBytes());
        }

        void poll(int attempt) throws Exception {
            ObjectMapper json=new ObjectMapper().registerModule(new JavaTimeModule());
            UUID eventId=UUID.randomUUID();
            var request=new SpeakingGradingRequestedV1(eventId,SpeakingGradingRequestedV1.EVENT_TYPE,Instant.now(),
                    SpeakingGradingRequestedV1.SOURCE,
                    new SpeakingGradingRequestedV1.Data(UUID.randomUUID(),UUID.randomUUID(),items));
            when(jobs.claimDue(eq(5),eq(3),any(),any())).thenReturn(List.of(new PlacementSpeakingJobStore.Job(eventId,
                    request.data().attemptId(),request.data().userId(),json.writeValueAsString(request),attempt,"correlation",null)));
            new PlacementSpeakingGradingJob(jobs,storage,speech,mock(LearningContentClient.class),grader,settings(),json,3,5,30)
                    .poll();
        }
    }
}
