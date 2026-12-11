package com.bonespirito.order.infra.kafka

import com.bonespirito.order.support.ResultMessages
import org.apache.avro.generic.GenericRecord
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.UUID

class RegistryResultDecoderTest {
    private companion object {
        const val HEADER = 9
        const val BODY = 4
        const val BROKEN = 0x7f
    }

    private val source = MemorySchemaSource().also { it.register(ResultMessages.CUSTOMER_ID, ResultMessages.customer) }
    private val decoder = RegistryResultDecoder(source)

    @Test
    fun `le o registro pelo id global`() {
        val orderId = UUID.randomUUID()
        val resultId = UUID.randomUUID()
        val address = UUID.randomUUID()
        val record = ResultMessages.customer(orderId, resultId, "Ada", address)
        val decoded = decoder.decode(ResultTopics.CUSTOMER, ResultMessages.encode(ResultMessages.CUSTOMER_ID, record))
        assertThat(decoded.get("orderId").toString()).isEqualTo(orderId.toString())
        assertThat((decoded.get("payload") as GenericRecord).get("legalName").toString()).isEqualTo("Ada")
    }

    @Test
    fun `prefixo errado e permanente`() {
        assertThatThrownBy { decoder.decode(ResultTopics.CUSTOMER, "sem-prefixo".toByteArray()) }
            .isInstanceOf(ResultDeserializationException::class.java)
    }

    @Test
    fun `timeout do registro sobe sem virar deserializacao`() {
        source.failAlways { SchemaLookupTimeoutException(IllegalStateException("demorou")) }
        val bytes = ResultMessages.encode(
            ResultMessages.CUSTOMER_ID,
            ResultMessages.customer(UUID.randomUUID(), UUID.randomUUID(), "Ada", UUID.randomUUID()),
        )
        assertThatThrownBy { decoder.decode(ResultTopics.CUSTOMER, bytes) }
            .isInstanceOf(SchemaLookupTimeoutException::class.java)
    }

    @Test
    fun `corpo que nao e avro e permanente`() {
        val bytes = ResultMessages.encode(
            ResultMessages.CUSTOMER_ID,
            ResultMessages.customer(UUID.randomUUID(), UUID.randomUUID(), "Ada", UUID.randomUUID()),
        )
        val broken = bytes.copyOf(HEADER) + ByteArray(BODY) { BROKEN.toByte() }
        assertThatThrownBy { decoder.decode(ResultTopics.CUSTOMER, broken) }
            .isInstanceOf(ResultDeserializationException::class.java)
    }
}
