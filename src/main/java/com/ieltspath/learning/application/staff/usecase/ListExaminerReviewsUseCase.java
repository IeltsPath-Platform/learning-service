package com.ieltspath.learning.application.staff.usecase;

import com.ieltspath.learning.domain.speaking.repository.SpeakingHumanReviewRequestRepository;
import com.ieltspath.learning.domain.writing.repository.HumanReviewRequestRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * The essays and Speaking answers a learner sent to an examiner, newest first, one page at a time. It lists only what
 * Learning holds (which essay or answer, which review in Assessment); whether the examiner finished and the band come from
 * Assessment's list of the learner's jobs (matched by {@code reviewSubmissionId}), so a page costs no call per item.
 */
@Service
public class ListExaminerReviewsUseCase {
    public static final int MAX_PAGE_SIZE = 50;
    public static final String WRITING = "WRITING";
    public static final String SPEAKING = "SPEAKING";

    private final HumanReviewRequestRepository requests;
    private final SpeakingHumanReviewRequestRepository speakingRequests;

    public ListExaminerReviewsUseCase(HumanReviewRequestRepository requests,
                                      SpeakingHumanReviewRequestRepository speakingRequests) {
        this.requests = requests;
        this.speakingRequests = speakingRequests;
    }

    public Page execute(UUID userId, int page, int size) {
        int pageNo = Math.max(0, page);
        int pageSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        int offset = pageNo * pageSize;
        // Each list is newest first, so the page is found among the first (offset + page + 1) rows of each; the extra row
        // tells whether there is a next page, without counting every row.
        int wanted = offset + pageSize + 1;
        List<Row> merged = Stream.concat(
                        requests.findByUser(userId, wanted, 0).stream().map(Row::writing),
                        speakingRequests.findByUser(userId, wanted, 0).stream().map(Row::speaking))
                .sorted(Comparator.comparing(Row::requestedAt).reversed().thenComparing(Row::submissionId))
                .skip(offset).limit(pageSize + 1L).toList();
        boolean hasNext = merged.size() > pageSize;
        return new Page(hasNext ? merged.subList(0, pageSize) : merged, pageNo, pageSize, hasNext);
    }

    /**
     * One request. {@code skill} is WRITING or SPEAKING. For Writing {@code source} is {@code LESSON}/{@code PRACTICE}, {@code
     * task} the task and {@code stem} the prompt; for Speaking {@code source} is {@code SPEAKING_PRACTICE}, {@code task} the
     * scope (PART or FULL), {@code stem} the title of the test and {@code wordCount} is 0.
     */
    public record Row(String skill, UUID submissionId, UUID reviewSubmissionId, String source, String task, String stem,
                      int wordCount, Instant requestedAt) {
        static Row writing(HumanReviewRequestRepository.Requested row) {
            return new Row(WRITING, row.submissionId(), row.reviewSubmissionId(), row.source(), row.task(), row.stem(),
                    row.wordCount(), row.requestedAt());
        }

        static Row speaking(SpeakingHumanReviewRequestRepository.Requested row) {
            return new Row(SPEAKING, row.submissionId(), row.reviewSubmissionId(), "SPEAKING_PRACTICE", row.scope(),
                    row.title(), 0, row.requestedAt());
        }
    }

    public record Page(List<Row> items, int page, int size, boolean hasNext) {}
}
