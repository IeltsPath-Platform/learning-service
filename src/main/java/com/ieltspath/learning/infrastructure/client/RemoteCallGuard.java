package com.ieltspath.learning.infrastructure.client;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Notices calls to other services made while a database transaction is open, which holds a connection (and the learner
 * lock, when taken) for as long as the other service takes to answer. The architecture test cannot see this, so the
 * client beans of this package are wrapped and every call checks for an active transaction.
 *
 * <p>{@link Mode#COUNT} (the default) only counts the call in {@code learning.remote_call.in_transaction} and logs the
 * first occurrence of each target and operation; {@link Mode#FAIL} also throws, which the tests switch on so that a new
 * violation fails the build; {@link Mode#OFF} leaves the clients unwrapped.
 */
public final class RemoteCallGuard implements BeanPostProcessor {
    public enum Mode {
        OFF, COUNT, FAIL;

        public static Mode parse(String value) {
            if (value == null || value.isBlank()) return COUNT;
            return switch (value.trim().toUpperCase(java.util.Locale.ROOT)) {
                case "OFF" -> OFF;
                case "FAIL" -> FAIL;
                default -> COUNT;
            };
        }
    }

    /** The calls that leave the service; everything else in this package is not wrapped. */
    static final String CLIENT_PACKAGE = "com.ieltspath.learning.infrastructure.client";
    static final String METRIC = "learning.remote_call.in_transaction";

    private static final Logger log = LoggerFactory.getLogger(RemoteCallGuard.class);

    private final Mode mode;
    private final ObjectProvider<MeterRegistry> metrics;
    private final Set<String> reported = ConcurrentHashMap.newKeySet();

    public RemoteCallGuard(Mode mode, ObjectProvider<MeterRegistry> metrics) {
        this.mode = mode;
        this.metrics = metrics;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (mode == Mode.OFF || !bean.getClass().getName().startsWith(CLIENT_PACKAGE + ".Rest")
                && !bean.getClass().getName().equals(CLIENT_PACKAGE + ".UserServiceStudyTimezones")) {
            return bean;
        }
        Class<?>[] ports = Arrays.stream(bean.getClass().getInterfaces())
                .filter(type -> type.getPackageName().matches("com\\.ieltspath\\.learning\\.application\\.[^.]+\\.port(\\..*)?"))
                .toArray(Class<?>[]::new);
        if (ports.length == 0) return bean;
        return Proxy.newProxyInstance(bean.getClass().getClassLoader(), ports, (proxy, method, args) -> {
            if (method.getDeclaringClass() != Object.class) check(method);
            try {
                return method.invoke(bean, args);
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        });
    }

    private void check(Method method) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) return;
        String target = method.getDeclaringClass().getSimpleName();
        String operation = method.getName();
        MeterRegistry registry = metrics.getIfAvailable();
        if (registry != null) registry.counter(METRIC, "target", target, "operation", operation).increment();
        if (reported.add(target + "#" + operation)) {
            log.warn("Remote call inside a transaction target={} operation={}", target, operation);
        }
        if (mode == Mode.FAIL) {
            throw new AssertionError("Remote call inside a transaction: " + target + "#" + operation);
        }
    }
}
