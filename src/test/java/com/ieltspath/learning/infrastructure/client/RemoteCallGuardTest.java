package com.ieltspath.learning.infrastructure.client;

import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RemoteCallGuardTest {
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @AfterEach
    void endTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void passesCallsThroughWhenNoTransactionIsOpen() {
        AccessClient client = wrapped(RemoteCallGuard.Mode.FAIL);

        assertThat(client.balance()).isEqualTo(7L);
        assertThat(registry.find(RemoteCallGuard.METRIC).counters()).isEmpty();
    }

    @Test
    void countsACallMadeInsideATransactionAndStillMakesIt() {
        AccessClient client = wrapped(RemoteCallGuard.Mode.COUNT);
        TransactionSynchronizationManager.setActualTransactionActive(true);

        assertThat(client.balance()).isEqualTo(7L);
        assertThat(client.balance()).isEqualTo(7L);

        assertThat(registry.get(RemoteCallGuard.METRIC).tag("target", "AccessClient").tag("operation", "balance")
                .counter().count()).isEqualTo(2.0);
    }

    @Test
    void failsACallMadeInsideATransactionInFailMode() {
        AccessClient client = wrapped(RemoteCallGuard.Mode.FAIL);
        TransactionSynchronizationManager.setActualTransactionActive(true);

        assertThatThrownBy(client::balance).isInstanceOf(AssertionError.class)
                .hasMessageContaining("AccessClient#balance");
    }

    @Test
    void rethrowsTheExceptionOfTheClientUnchanged() {
        AccessClient client = wrapped(RemoteCallGuard.Mode.FAIL);

        assertThatThrownBy(() -> client.debit(UUID.randomUUID(), 1, UUID.randomUUID(), "key", "x"))
                .isInstanceOf(AccessUnavailableException.class);
    }

    @Test
    void leavesTheClientUnwrappedWhenOff() {
        RemoteCallGuard guard = new RemoteCallGuard(RemoteCallGuard.Mode.OFF, provider());
        RestAccessClientStub bean = new RestAccessClientStub();

        assertThat(guard.postProcessAfterInitialization(bean, "restAccessClient")).isSameAs(bean);
    }

    @Test
    void leavesOtherBeansAlone() {
        RemoteCallGuard guard = new RemoteCallGuard(RemoteCallGuard.Mode.FAIL, provider());
        Object other = new Object();

        assertThat(guard.postProcessAfterInitialization(other, "other")).isSameAs(other);
    }

    private AccessClient wrapped(RemoteCallGuard.Mode mode) {
        RemoteCallGuard guard = new RemoteCallGuard(mode, provider());
        return (AccessClient) guard.postProcessAfterInitialization(new RestAccessClientStub(), "restAccessClient");
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<io.micrometer.core.instrument.MeterRegistry> provider() {
        ObjectProvider<io.micrometer.core.instrument.MeterRegistry> provider = org.mockito.Mockito.mock(ObjectProvider.class);
        org.mockito.Mockito.when(provider.getIfAvailable()).thenReturn(registry);
        return provider;
    }
}
