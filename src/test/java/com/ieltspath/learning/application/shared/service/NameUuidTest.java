package com.ieltspath.learning.application.shared.service;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class NameUuidTest {
    @Test
    void matchesTheKnownVersion5IdOfTheDnsNamespace() {
        // uuid.uuid5(uuid.NAMESPACE_DNS, "www.example.com")
        assertThat(NameUuid.v5(NameUuid.DNS_NAMESPACE, "www.example.com"))
                .isEqualTo(UUID.fromString("2ed6657d-e927-568b-95e1-2665a8aea6a2"));
    }

    @Test
    void theSameNameAlwaysGivesTheSameVersion5Id() {
        UUID first = NameUuid.v5(NameUuid.DNS_NAMESPACE, "report-1");

        assertThat(NameUuid.v5(NameUuid.DNS_NAMESPACE, "report-1")).isEqualTo(first);
        assertThat(NameUuid.v5(NameUuid.DNS_NAMESPACE, "report-2")).isNotEqualTo(first);
        assertThat(first.version()).isEqualTo(5);
    }
}
