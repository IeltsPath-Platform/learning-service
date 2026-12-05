package com.ieltspath.learning.application.shared.service;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RemoteReadsTest {
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final TransactionTemplate transaction = new TransactionTemplate(manager);
    private final List<String> events = new ArrayList<>();

    RemoteReadsTest() {
        when(manager.getTransaction(any())).thenAnswer(call -> {
            events.add("open");
            return new SimpleTransactionStatus();
        });
    }

    @Test
    void aCallIsMadeOutsideTheTransactionAndTheBodyRunsAgainWithItsAnswer() {
        List<String> seen = new ArrayList<>();

        String result = RemoteReads.run(transaction, reads -> {
            seen.add("body");
            String first = reads.get("first", () -> { events.add("call first"); return "A"; });
            String second = reads.get("second", () -> { events.add("call second"); return "B"; });
            return first + second;
        });

        assertEquals("AB", result);
        // Each call is made between two transactions, never inside one, and only once.
        assertEquals(List.of("open", "call first", "open", "call second", "open"), events);
        assertEquals(3, seen.size());
    }

    @Test
    void anAnswerReadBeforeTheTransactionIsUsedWithoutAStop() {
        String result = RemoteReads.run(transaction, new RemoteReads().with("lesson", "L"),
                reads -> reads.get("lesson", () -> { throw new AssertionError("must not be called"); }));

        assertEquals("L", result);
        verify(manager, times(1)).getTransaction(any());
    }

    @Test
    void aFailingCallFailsTheRequestAtItsPointAfterEarlierRulesHaveRefused() {
        var failure = new IllegalStateException("content unavailable");

        assertThrows(IllegalStateException.class, () -> RemoteReads.run(transaction, reads -> {
            reads.get("first", () -> "A");
            return reads.get("second", () -> { throw failure; });
        }));
        assertEquals(failure.getMessage(), "content unavailable");
    }

    @Test
    void aRuleThatRefusesBeforeTheCallNeverMakesIt() {
        var refused = new IllegalArgumentException("refused");

        var thrown = assertThrows(IllegalArgumentException.class, () -> RemoteReads.run(transaction, reads -> {
            if (true) throw refused;
            return reads.get("never", () -> { throw new AssertionError("must not be called"); });
        }));

        assertEquals(refused, thrown);
    }

    @Test
    void aNullAnswerIsKeptAndNotAskedAgain() {
        int[] calls = {0};

        Object result = RemoteReads.run(transaction, reads -> {
            reads.get("nothing", () -> { calls[0]++; return null; });
            return reads.get("nothing", () -> { calls[0]++; return null; });
        });

        assertEquals(null, result);
        assertEquals(1, calls[0]);
    }

    @Test
    void aKeyThatChangesOnEveryRunIsStoppedInsteadOfLoopingForever() {
        assertThrows(IllegalStateException.class, () -> RemoteReads.run(transaction,
                reads -> reads.get(UUID.randomUUID().toString(), () -> "x")));
    }

    @Test
    void keysCarryTheCallsArguments() {
        UUID a = UUID.randomUUID();

        assertEquals(RemoteReads.key("sets", a, List.of(1, 2)), RemoteReads.key("sets", a, List.of(1, 2)));
        assertEquals(false, RemoteReads.key("sets", a).equals(RemoteReads.key("sets", UUID.randomUUID())));
    }
}
