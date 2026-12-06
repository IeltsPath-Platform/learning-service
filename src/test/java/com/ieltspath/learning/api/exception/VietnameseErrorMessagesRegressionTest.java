package com.ieltspath.learning.api.exception;

import com.ieltspath.commonsecurity.error.VietnameseErrorMessages;
import com.ieltspath.learning.application.shared.exception.InsufficientPointsException;
import com.ieltspath.learning.domain.curriculum.exception.LearningGateException;
import com.ieltspath.learning.domain.gamification.exception.HeartsDepletedException;
import com.ieltspath.learning.domain.practice.exception.PracticeAttemptAlreadySubmittedException;
import com.ieltspath.learning.domain.shared.exception.ConflictException;
import com.ieltspath.learning.domain.study.exception.StudyTrackingException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import com.ieltspath.learning.api.shared.exception.GlobalExceptionHandler;
import com.ieltspath.learning.api.study.exception.StudyDataExceptionHandler;

class VietnameseErrorMessagesRegressionTest {

    @Test
    void domainAndApplicationExceptionsUseVietnameseMessages() {
        List<RuntimeException> exceptions = List.of(
                new ConflictException(),
                new InsufficientPointsException(),
                new HeartsDepletedException(Instant.now(), 10),
                new PracticeAttemptAlreadySubmittedException(),
                new LearningGateException("REVIEW_REQUIRED", List.of()),
                new LearningGateException("TOPIC_LOCKED", List.of()),
                new LearningGateException("LESSON_LOCKED", List.of()),
                new LearningGateException("PRACTICE_REQUIRED", List.of()),
                new LearningGateException("PAYWALL", List.of())
        );

        for (RuntimeException exception : exceptions) {
            assertThat(VietnameseErrorMessages.isVietnamese(exception.getMessage()))
                    .as("Expected Vietnamese message for %s, got: %s",
                            exception.getClass().getSimpleName(), exception.getMessage())
                    .isTrue();
        }
    }

    /**
     * The handler shows the message of a {@code LearningRequestException} as is, so every sentence written for one must be
     * Vietnamese; the safety net in the handler would otherwise swap it for a vague sentence. Codes are not messages.
     */
    @Test
    void everyLearningRequestExceptionInTheSourcesCarriesAVietnameseMessage() throws IOException {
        List<String> english = new ArrayList<>();
        try (Stream<Path> sources = Files.walk(Path.of("src/main/java"))) {
            for (Path source : sources.filter(path -> path.toString().endsWith(".java")).toList()) {
                String text = Files.readString(source);
                int from = 0;
                while ((from = text.indexOf("new LearningRequestException(", from)) >= 0) {
                    from += "new LearningRequestException(".length();
                    List<String> literals = literalsUntilClosingParenthesis(text, from).stream()
                            .filter(literal -> !CODE.matcher(literal).matches()).toList();
                    if (!literals.isEmpty() && literals.stream().noneMatch(VietnameseErrorMessages::isVietnamese)) {
                        english.add(source.getFileName() + ": " + literals);
                    }
                }
            }
        }
        assertThat(english).as("LearningRequestException messages without Vietnamese").isEmpty();
    }

    private static final Pattern CODE = Pattern.compile("[A-Z0-9_]*");

    private static List<String> literalsUntilClosingParenthesis(String text, int from) {
        List<String> literals = new ArrayList<>();
        int depth = 1;
        for (int index = from; index < text.length() && depth > 0; index++) {
            char current = text.charAt(index);
            if (current == '"') {
                int end = index + 1;
                while (text.charAt(end) != '"') end += text.charAt(end) == '\\' ? 2 : 1;
                literals.add(text.substring(index + 1, end));
                index = end;
            } else if (current == '(') {
                depth++;
            } else if (current == ')') {
                depth--;
            }
        }
        return literals;
    }

    @Test
    void handlersReplaceNonVietnameseMessages() {
        GlobalExceptionHandler global = new GlobalExceptionHandler();
        StudyDataExceptionHandler studyData = new StudyDataExceptionHandler();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/learning/study-sessions/123");

        var forbidden = global.forbidden(new org.springframework.security.access.AccessDeniedException("Denied"), request);
        assertThat(forbidden.getBody()).isNotNull();
        assertThat(VietnameseErrorMessages.isVietnamese(forbidden.getBody().message())).isTrue();

        var study = studyData.studyTracking(new StudyTrackingException("SESSION_NOT_FOUND"), request);
        assertThat(study.getBody()).isNotNull();
        assertThat(study.getBody().details()).containsEntry("code", "SESSION_NOT_FOUND");
        assertThat(VietnameseErrorMessages.isVietnamese(study.getBody().message())).isTrue();

        var bad = studyData.badRequest(new IllegalArgumentException("Raw English error"), request);
        assertThat(bad.getBody()).isNotNull();
        assertThat(VietnameseErrorMessages.isVietnamese(bad.getBody().message())).isTrue();
    }
}
