package com.bonespirito.customers.application

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.UUID

class ResultIdsTest {
    @Test
    fun `o vetor do RFC 4122 fecha o UUIDv5`() {
        val dns = UUID.fromString("6ba7b810-9dad-11d1-80b4-00c04fd430c8")
        assertThat(uuidV5(dns, "www.example.com"))
            .isEqualTo(UUID.fromString("2ed6657d-e927-568b-95e1-2665a8aea6a2"))
    }

    @Test
    fun `a mesma tentativa repete o resultId e outra tentativa muda`() {
        val ids = ResultIds()
        val first = ids.of("task-1", 1)
        assertThat(ids.of("task-1", 1)).isEqualTo(first)
        assertThat(ids.of("task-1", 2)).isNotEqualTo(first)
    }
}
