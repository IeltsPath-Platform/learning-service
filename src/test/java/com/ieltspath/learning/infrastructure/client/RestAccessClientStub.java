package com.ieltspath.learning.infrastructure.client;

import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.port.AccessClient;

import java.util.UUID;

/** Stands in for a client of this package, so the guard treats it like the real ones. */
class RestAccessClientStub implements AccessClient {
    @Override public long balance() { return 7L; }

    @Override public boolean premium() { return false; }

    @Override public boolean premiumOf(UUID userId) { return false; }

    @Override
    public UUID debit(UUID userId, int amount, String referenceType, UUID referenceId, String idempotencyKey,
                      String description) {
        throw new AccessUnavailableException(503);
    }
}
