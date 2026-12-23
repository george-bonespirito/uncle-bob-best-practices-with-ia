package com.bonespirito.products.infra.avro

import com.bonespirito.products.application.ProductSnapshotLine
import com.bonespirito.products.application.PublishedResult
import com.bonespirito.products.application.ResultKey
import com.bonespirito.products.infra.registry.SchemaCatalog
import org.apache.avro.Schema
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.io.path.readText

/**
 * O `:products` não depende do `:order`. O teste lê o fonte do mapper e do
 * decoder do DE-5 no disco e quebra se o `.avsc` deixar de ter o que eles leem.
 */
class ProductResultContractTest {
    private val codec = ProductResultCodec(SchemaCatalog { 2L })

    @Test
    fun `o avsc tem os campos que o ResultRecordMapper le`() {
        val productsFn = source("order/src/main/kotlin/com/bonespirito/order/infra/kafka/ResultRecordMapper.kt")
            .substringAfter("private fun products(")
            .substringBefore("private fun prices(")
        listOf("productSnapshots", "\"sku\"", "\"name\"", "\"category\"", "\"status\"").forEach { field ->
            assertThat(productsFn).contains(field)
        }
        val schema = Schema.Parser().parse(codec.schemaText())
        val payload = schema.getField("payload").schema().types.first { it.type == Schema.Type.RECORD }
        val line = payload.getField("productSnapshots").schema().elementType
        assertThat(line.fields.map { it.name() }).containsExactly("sku", "name", "category", "status")
        assertThat(line.fields.map { it.schema().type }).containsOnly(Schema.Type.STRING)
        val bytes = codec.bytes(
            PublishedResult.Success(
                key = key(),
                lines = listOf(ProductSnapshotLine("FUR-1", "Furadeira", "Ferramentas", "INACTIVE")),
            ),
        )
        assertThat(bytes[0]).isEqualTo(0)
        assertThat(AvroWire.globalId(bytes)).isEqualTo(2L)
    }

    @Test
    fun `o prefixo do fio e o que o RegistryResultDecoder exige`() {
        val decoder = source("order/src/main/kotlin/com/bonespirito/order/infra/kafka/RegistryResultDecoder.kt")
        assertThat(decoder).contains("payload[0] != MAGIC")
        assertThat(decoder).contains("const val HEADER = 9")
        assertThat(decoder).contains("const val LONG_BYTES = 8")
        val bytes = codec.bytes(PublishedResult.Failure(key(), "PRODUCT_NOT_FOUND"))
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
