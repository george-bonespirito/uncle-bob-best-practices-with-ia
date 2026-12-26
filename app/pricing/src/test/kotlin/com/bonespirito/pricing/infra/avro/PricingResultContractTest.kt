package com.bonespirito.pricing.infra.avro

import com.bonespirito.pricing.application.PublishedResult
import com.bonespirito.pricing.application.ResultKey
import com.bonespirito.pricing.application.UnitPriceLine
import com.bonespirito.pricing.infra.registry.SchemaCatalog
import org.apache.avro.Schema
import org.apache.avro.generic.GenericRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.io.path.readText

/**
 * O `:pricing` não depende do `:order`. O teste lê o fonte do mapper e do
 * decoder do DE-5 no disco e quebra se o `.avsc` deixar de ter o que eles leem.
 */
class PricingResultContractTest {
    private val codec = PricingResultCodec(SchemaCatalog { 3L })

    @Test
    fun `o avsc tem os campos que o ResultRecordMapper le e o preco 12_50 guarda a escala`() {
        val pricesFn = source("order/src/main/kotlin/com/bonespirito/order/infra/kafka/ResultRecordMapper.kt")
            .substringAfter("private fun prices(")
            .substringBefore("private fun payload(")
        listOf("unitPrices", "\"sku\"", "\"unitPrice\"", "\"currency\"", "BigDecimal").forEach { field ->
            assertThat(pricesFn).contains(field)
        }
        val schema = Schema.Parser().parse(codec.schemaText())
        val payload = schema.getField("payload").schema().types.first { it.type == Schema.Type.RECORD }
        val line = payload.getField("unitPrices").schema().elementType
        assertThat(line.fields.map { it.name() }).containsExactly("sku", "unitPrice", "currency")
        assertThat(line.fields.map { it.schema().type }).containsOnly(Schema.Type.STRING)
        val bytes = codec.bytes(
            PublishedResult.Success(
                key = key(),
                lines = listOf(UnitPriceLine("FUR-1", "12.50", "BRL")),
            ),
        )
        assertThat(bytes[0]).isEqualTo(0)
        assertThat(AvroWire.globalId(bytes)).isEqualTo(3L)
        val decoded = AvroWire.decode(schema, bytes).get("payload") as GenericRecord
        val row = (decoded.get("unitPrices") as List<*>).single() as GenericRecord
        val text = row.get("unitPrice").toString()
        val amount = BigDecimal(text)
        assertThat(text).isEqualTo("12.50")
        assertThat(amount).isEqualByComparingTo("12.50")
        assertThat(amount.scale()).isEqualTo(2)
        assertThat(row.get("currency").toString()).isEqualTo("BRL")
    }

    @Test
    fun `o prefixo do fio e o que o RegistryResultDecoder exige`() {
        val decoder = source("order/src/main/kotlin/com/bonespirito/order/infra/kafka/RegistryResultDecoder.kt")
        assertThat(decoder).contains("payload[0] != MAGIC")
        assertThat(decoder).contains("const val HEADER = 9")
        assertThat(decoder).contains("const val LONG_BYTES = 8")
        val bytes = codec.bytes(PublishedResult.Failure(key(), "PRICE_NOT_FOUND"))
        assertThat(bytes.size).isGreaterThan(AvroWire.HEADER)
        assertThat(bytes[0]).isEqualTo(AvroWire.MAGIC)
        val record = AvroWire.decode(Schema.Parser().parse(codec.schemaText()), bytes)
        assertThat(record.get("payload")).isNull()
        assertThat(record.get("outcome").toString()).isEqualTo("FAILURE")
    }

    private fun key() = ResultKey(
        orderId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        resultId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
        workflowTaskId = "task-9",
        attempt = 1,
        occurredAt = Instant.parse("2026-12-15T12:00:00Z"),
    )

    private fun source(relativeToApp: String): String {
        val candidates = listOf(Path.of("..", relativeToApp), Path.of(relativeToApp))
        val path = candidates.firstOrNull { Files.isRegularFile(it) }
            ?: error("fonte do DE-5 ausente: $relativeToApp")
        return path.readText()
    }
}
