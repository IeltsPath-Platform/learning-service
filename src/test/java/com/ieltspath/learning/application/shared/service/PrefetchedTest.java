package com.ieltspath.learning.application.shared.service;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PrefetchedTest {
    @Test
    void aValueReadEarlierIsUsedWithoutTheFallback() {
        AtomicInteger fallbackCalls = new AtomicInteger();

        String value = Prefetched.of(() -> "read").or(() -> { fallbackCalls.incrementAndGet(); return "fallback"; });

        assertEquals("read", value);
        assertEquals(0, fallbackCalls.get());
    }

    @Test
    void aFailureIsKeptNotThrownWhenReadingAndRaisedWhereTheValueIsUsed() {
        var failure = new IllegalStateException("content unavailable");
        Prefetched<String> read = Prefetched.of(() -> { throw failure; });

        assertSame(failure, assertThrows(IllegalStateException.class, () -> read.or(() -> "fallback")));
    }

    @Test
    void withoutAReadTheFallbackAnswers() {
        assertEquals("fallback", Prefetched.<String>none().or(() -> "fallback"));
    }
}
