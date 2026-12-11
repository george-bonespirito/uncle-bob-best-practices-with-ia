package com.bonespirito.order.infra.kafka

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.dao.TransientDataAccessResourceException

class ConsumerRetryTest {
    @Test
    fun `falha de banco espera 200, 500 e 1000 e desiste na terceira`() {
        val waits = mutableListOf<Long>()
        var calls = 0
        val outcome = ConsumerRetry { waits.add(it) }.run {
            calls += 1
            throw TransientDataAccessResourceException("banco")
        }
        assertThat(calls).isEqualTo(3)
        assertThat(waits).containsExactly(200L, 500L, 1_000L)
        val giveUp = outcome as RetryOutcome.GiveUp
        assertThat(giveUp.attempt).isEqualTo(3)
        assertThat(giveUp.error).isInstanceOf(TransientDataAccessResourceException::class.java)
    }

    @Test
    fun `timeout do registro espera as tres pausas`() {
        val waits = mutableListOf<Long>()
        var calls = 0
        val outcome = ConsumerRetry { waits.add(it) }.run {
            calls += 1
            throw SchemaLookupTimeoutException(IllegalStateException("demorou"))
        }
        assertThat(calls).isEqualTo(3)
        assertThat(waits).containsExactly(200L, 500L, 1_000L)
        assertThat((outcome as RetryOutcome.GiveUp).error).isInstanceOf(SchemaLookupTimeoutException::class.java)
    }

    @Test
    fun `deserializacao vai ao fim na hora`() {
        val waits = mutableListOf<Long>()
        var calls = 0
        val outcome = ConsumerRetry { waits.add(it) }.run {
            calls += 1
            throw ResultDeserializationException("avro")
        }
        assertThat(calls).isEqualTo(1)
        assertThat(waits).isEmpty()
        assertThat((outcome as RetryOutcome.GiveUp).attempt).isEqualTo(1)
    }

    @Test
    fun `excecao desconhecida vai ao fim na hora`() {
        val waits = mutableListOf<Long>()
        var calls = 0
        val outcome = ConsumerRetry { waits.add(it) }.run {
            calls += 1
            error("nunca-vista")
        }
        assertThat(calls).isEqualTo(1)
        assertThat(waits).isEmpty()
        assertThat(dltReason((outcome as RetryOutcome.GiveUp).error)).isEqualTo("IllegalStateException")
        assertThat(dltReason(outcome.error)).doesNotContain("nunca-vista")
    }

    @Test
    fun `a segunda tentativa que funciona nao desiste`() {
        var calls = 0
        val outcome = ConsumerRetry { }.run {
            calls += 1
            if (calls == 1) {
                throw SchemaLookupTimeoutException(IllegalStateException("demorou"))
            }
            "ok"
        }
        assertThat(calls).isEqualTo(2)
        assertThat(outcome).isEqualTo(RetryOutcome.Done("ok", 2))
    }
}
