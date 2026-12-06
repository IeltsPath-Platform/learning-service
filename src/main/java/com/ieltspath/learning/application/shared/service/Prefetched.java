package com.ieltspath.learning.application.shared.service;

import java.util.function.Supplier;

/**
 * A read of another service made before a transaction opens. If the read failed, the failure is raised where the value
 * is used, so a request is refused in the same order as when the read happened at that point.
 */
public final class Prefetched<T> {
    private static final Prefetched<?> NONE = new Prefetched<>(null, null, false);

    private final T value;
    private final RuntimeException failure;
    private final boolean present;

    private Prefetched(T value, RuntimeException failure, boolean present) {
        this.value = value;
        this.failure = failure;
        this.present = present;
    }

    /** Runs {@code read} now; a failure is kept, not thrown. */
    public static <T> Prefetched<T> of(Supplier<T> read) {
        try {
            return new Prefetched<>(read.get(), null, true);
        } catch (RuntimeException failure) {
            return new Prefetched<>(null, failure, true);
        }
    }

    /** Nothing was read; {@link #or} falls back. */
    @SuppressWarnings("unchecked")
    public static <T> Prefetched<T> none() {
        return (Prefetched<T>) NONE;
    }

    /** The value read earlier (or its failure, thrown now); without a read, whatever {@code fallback} gives. */
    public T or(Supplier<T> fallback) {
        if (!present) return fallback.get();
        if (failure != null) throw failure;
        return value;
    }
}
