package com.bonespirito.customers.infra.avro

import com.bonespirito.customers.application.PublishedResult
import com.bonespirito.customers.application.ResultKey
import com.bonespirito.customers.infra.registry.SchemaCatalog
import org.apache.avro.generic.GenericRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class CustomerResultCodecTest {
    private val schemaId = 9L
    private val codec = CustomerResultCodec(SchemaCatalog { schemaId })
    private val key = ResultKey(
        orderId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        resultId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
        workflowTaskId = "task-9",
        attempt = 1,
        occurredAt = Instant.parse("2026-12-15T12:00:00Z"),
    )

    @Test
    fun `sucesso sai com legalName e failureReason nulo de verdade`() {
        val bytes = codec.bytes(
            PublishedResult.Success(
                key = key,
                legalName = "Ada Lovelace",
                document = "52998224725",
                defaultDeliveryAddressId = UUID.fromString("33333333-3333-3333-3333-333333333333"),
            ),
        )
        val record = decoded(bytes)
        val payload = record.get("payload") as GenericRecord
        assertThat(AvroWire.globalId(bytes)).isEqualTo(schemaId)
        assertThat(payload.schema.getField("legalName")).isNotNull
        assertThat(payload.schema.getField("name")).isNull()
        assertThat(payload.get("legalName").toString()).isEqualTo("Ada Lovelace")
        assertThat(record.get("failureReason")).isNull()
    }

    @Test
    fun `falha deixa o payload nulo e nao grava o texto null`() {
        val bytes = codec.bytes(PublishedResult.Failure(key, "CUSTOMER_NOT_FOUND"))
        val record = decoded(bytes)
        assertThat(record.get("outcome").toString()).isEqualTo("FAILURE")
        assertThat(record.get("failureReason").toString()).isEqualTo("CUSTOMER_NOT_FOUND")
        assertThat(record.get("payload")).isNull()
        assertThat(record.get("payload")?.toString()).isNotEqualTo("null")
    }

    private fun decoded(bytes: ByteArray): GenericRecord {
        val schema = org.apache.avro.Schema.Parser().parse(codec.schemaText())
        return AvroWire.decode(schema, bytes)
    }
}
