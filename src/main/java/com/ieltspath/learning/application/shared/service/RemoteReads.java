package com.ieltspath.learning.application.shared.service;

import org.springframework.transaction.support.TransactionTemplate;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Lets a transaction use what other services answer without asking them while it is open.
 *
 * <p>The body runs in a transaction and wraps each call to another service in {@link #get}. A call whose answer is not held
 * yet stops the transaction (it rolls back), {@link #run} makes the call with nothing held, and the body runs again with the
 * answer. The body therefore asks exactly the calls it asked before, in the same order, and a failing call fails the request at
 * the same point; only the database work in front of a call is repeated.
 *
 * <p>The body must be safe to run again: it may write only to the database inside its own transaction, and a key must be the
 * same on every run (built from the call's arguments, never from a random value).
 */
public final class RemoteReads {
    /** Each distinct call stops the body once, so this only guards against a key that changes on every run. */
    private static final int MAX_PASSES = 64;

    private final Map<String, Object> answers = new HashMap<>();

    /** Adds an answer already read before the transaction, so the body does not have to stop for it. */
    public <T> RemoteReads with(String key, T answer) {
        answers.put(key, answer);
        return this;
    }

    /** A key made of a call's name and its arguments. */
    public static String key(String call, Object... arguments) {
        return call + Arrays.deepToString(arguments);
    }

    /** The answer for {@code key}; when it is not held, stops the transaction so that {@code call} is made outside it. */
    @SuppressWarnings("unchecked")
    public <T> T get(String key, Supplier<T> call) {
        if (answers.containsKey(key)) return (T) answers.get(key);
        throw new Stop(key, call);
    }

    /** Runs {@code body} in {@code transaction}, making the calls it stops for outside it, until it completes. */
    public static <R> R run(TransactionTemplate transaction, Function<RemoteReads, R> body) {
        return run(transaction, new RemoteReads(), body);
    }

    /** As {@link #run(TransactionTemplate, Function)}, starting from the answers already in {@code reads}. */
    public static <R> R run(TransactionTemplate transaction, RemoteReads reads, Function<RemoteReads, R> body) {
        for (int pass = 1; ; pass++) {
            try {
                return transaction.execute(status -> body.apply(reads));
            } catch (Stop stop) {
                if (pass >= MAX_PASSES) {
                    throw new IllegalStateException("A transaction asked for more than " + MAX_PASSES + " remote reads");
                }
                reads.answers.put(stop.key, stop.call.get());
            }
        }
    }

    private static final class Stop extends RuntimeException {
        private final String key;
        private final Supplier<?> call;

        Stop(String key, Supplier<?> call) {
            super(null, null, false, false);
            this.key = key;
            this.call = call;
        }
    }
}
