package com.bonespirito.pricing.infra.avro

import com.bonespirito.pricing.application.PublishedResult
import com.bonespirito.pricing.application.ResultKey
import com.bonespirito.pricing.application.UnitPriceLine
import com.bonespirito.pricing.infra.registry.SchemaCatalog
import org.apache.avro.generic.GenericRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

class PricingResultCodecTest {
    private val schemaId = 9L
    private val codec = PricingResultCodec(SchemaCatalog { schemaId })
    private val key = ResultKey(
        orderId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        resultId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
        workflowTaskId = "task-9",
        attempt = 1,
        occurredAt = Instant.parse("2026-12-15T12:00:00Z"),
    )

    @Test
    fun `sucesso sai com sku unitPrice e currency e failureReason nulo`() {
        val bytes = codec.bytes(
            PublishedResult.Success(
                key = key,
                lines = listOf(UnitPriceLine("FUR-1", "12.50", "BRL")),
            ),
        )
        val record = decoded(bytes)
        val payload = record.get("payload") as GenericRecord
        val rows = payload.get("unitPrices") as List<*>
        val line = rows.single() as GenericRecord
        val text = line.get("unitPrice").toString()
        assertThat(AvroWire.globalId(bytes)).isEqualTo(schemaId)
        assertThat(bytes[0]).isEqualTo(AvroWire.MAGIC)
        assertThat(line.get("sku").toString()).isEqualTo("FUR-1")
        assertThat(text).isEqualTo("12.50")
        assertThat(BigDecimal(text).scale()).isEqualTo(2)
        assertThat(line.get("currency").toString()).isEqualTo("BRL")
        assertThat(record.get("failureReason")).isNull()
    }

    @Test
    fun `falha deixa o payload nulo e nao grava o texto null`() {
        val bytes = codec.bytes(PublishedResult.Failure(key, "PRICE_NOT_FOUND"))
        val record = decoded(bytes)
        assertThat(record.get("outcome").toString()).isEqualTo("FAILURE")
        assertThat(record.get("failureReason").toString()).isEqualTo("PRICE_NOT_FOUND")
        assertThat(record.get("payload")).isNull()
        assertThat(record.get("payload")?.toString()).isNotEqualTo("null")
    }

    private fun decoded(bytes: ByteArray): GenericRecord {
        val schema = org.apache.avro.Schema.Parser().parse(codec.schemaText())
        return AvroWire.decode(schema, bytes)
    }
}
