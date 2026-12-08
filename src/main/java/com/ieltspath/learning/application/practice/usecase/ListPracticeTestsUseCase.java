package com.ieltspath.learning.application.practice.usecase;

import com.ieltspath.learning.application.shared.port.TestPackageContent;
import com.ieltspath.learning.application.curriculum.service.CourseMilestones;
import com.ieltspath.learning.application.practice.result.PracticeTestMilestoneResult;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.assessment.aggregate.PracticeTestAssignment;
import com.ieltspath.learning.domain.assessment.repository.PracticeTestAssignmentRepository;
import com.ieltspath.learning.domain.curriculum.entity.TopicProgress;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase;

@Service
public class ListPracticeTestsUseCase {
    private final LearnerLock lock;
    private final RefreshLearningTopicsUseCase refresh;
    private final LearnerCurriculumRepository curricula;
    private final TestPackageContent content;
    private final PracticeTestAssignmentRepository assignments;
    private final CourseMilestones milestoneCounts;
    private final TransactionTemplate transaction;
    public ListPracticeTestsUseCase(LearnerLock lock,RefreshLearningTopicsUseCase refresh,
            LearnerCurriculumRepository curricula,TestPackageContent content,PracticeTestAssignmentRepository assignments,
            CourseMilestones milestoneCounts,PlatformTransactionManager transactionManager) {
        this.transaction=new TransactionTemplate(transactionManager);
        this.milestoneCounts=milestoneCounts;this.lock=lock;this.refresh=refresh;this.curricula=curricula;this.content=content;this.assignments=assignments;
    }
    /**
     * The topic order is read first; the rules then run under the lock in a short transaction. The milestones are read
     * only once the course is known to be the learner's (a missing course is answered before Content is asked), and the
     * rules run again with them.
     */
    public List<PracticeTestMilestoneResult> execute(UUID userId,UUID courseId) {
        var sequence=refresh.fetchSequence();
        List<LearningContentClient.PracticeTestMilestone> milestones=null;
        while (true) {
            var loaded=milestones;
            Optional<List<PracticeTestMilestoneResult>> listed=transaction.execute(status -> list(userId,courseId,sequence,loaded));
            if (listed.isPresent()) return listed.get();
            milestones=content.getPracticeTestMilestones(courseId);
        }
    }

    private Optional<List<PracticeTestMilestoneResult>> list(UUID userId,UUID courseId,
            List<LearningContentClient.Topic> sequence,List<LearningContentClient.PracticeTestMilestone> milestones) {
        lock.lock(userId);
        refresh.apply(userId,sequence);
        var topics=curricula.find(userId).topics().stream()
                .filter(t -> courseId.equals(t.courseId()) && t.sequenceOrder()!=null)
                .sorted(Comparator.comparingInt(TopicProgress::sequenceOrder)).toList();
        if (topics.isEmpty()) throw new LearningRequestException(404,"COURSE_NOT_FOUND","Không tìm thấy khóa học đang hoạt động.");
        if (milestones==null) return Optional.empty();
        milestoneCounts.remember(courseId,milestones.size());
        var assigned=assignments.findByCourse(userId,courseId).stream()
                .collect(Collectors.toMap(PracticeTestAssignment::packageId,Function.identity()));
        return Optional.of(milestones.stream().sorted(Comparator.comparingInt(LearningContentClient.PracticeTestMilestone::afterTopicSequence)
                .thenComparing(LearningContentClient.PracticeTestMilestone::code)).map(m -> {
            var a=assigned.get(m.packageId());
            boolean done=a!=null && a.isConsumed();
            // Positions are local to this course, whereas topic_progress.sequence_order is global.
            boolean available=m.afterTopicSequence()>0 && m.afterTopicSequence()<=topics.size()
                    && topics.get(m.afterTopicSequence()-1).done();
            return new PracticeTestMilestoneResult(m.packageId(),m.packageVersionId(),m.code(),m.title(),
                    m.afterTopicSequence(),done?"DONE":available?"AVAILABLE":"LOCKED",
                    a==null || a.awaitingExaminer()?null:a.percent(), a!=null && a.awaitingExaminer());
        }).toList());
    }
}
