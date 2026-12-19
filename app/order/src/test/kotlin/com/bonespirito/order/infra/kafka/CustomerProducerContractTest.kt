package com.bonespirito.order.infra.kafka

import com.bonespirito.order.domain.policy.EnrichmentOutcome
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.apache.avro.generic.GenericDatumWriter
import org.apache.avro.generic.GenericRecord
import org.apache.avro.io.EncoderFactory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID

/**
 * O `.avsc` do produtor (Customers) é a fonte. Este teste o codifica e o lê
 * com o decoder e o mapper do DE-5. Sem dependência de produção entre os módulos:
 * o arquivo entra pelo caminho no repositório.
 */
class CustomerProducerContractTest {
    private val schema = Schema.Parser().parse(schemaFile())
    private val source = MemorySchemaSource().also { it.register(SCHEMA_ID, schema) }
    private val decoder = RegistryResultDecoder(source)
    private val mapper = ResultRecordMapper()

    @Test
    fun `legalName do avsc chega no mapper e o opcional nulo nao vira o texto null`() {
        val orderId = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val resultId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val address = UUID.fromString("33333333-3333-3333-3333-333333333333")
        val payloadSchema = recordBranch("payload")
        assertThat(payloadSchema.getField("legalName")).isNotNull
        assertThat(payloadSchema.getField("name")).isNull()
        val payload = GenericData.Record(payloadSchema)
        payload.put("legalName", "Ada Lovelace")
        payload.put("document", "52998224725")
        payload.put("defaultDeliveryAddressId", address.toString())
        val record = envelope(orderId, resultId, "SUCCESS", null, payload)
        val decoded = decoder.decode(ResultTopics.CUSTOMER, encode(record))
        assertThat(decoded.get("failureReason")).isNull()
        val event = mapper.toEvent(ResultTopics.CUSTOMER, decoded)
        assertThat(event.command.enrichment.outcome).isEqualTo(EnrichmentOutcome.SUCCESS)
        assertThat(event.command.enrichment.customer?.legalName).isEqualTo("Ada Lovelace")
        assertThat(event.command.enrichment.customer?.document).isEqualTo("52998224725")
        assertThat(event.command.enrichment.customer?.defaultDeliveryAddressId).isEqualTo(address)
        assertThat(event.command.resultId).isEqualTo(resultId)
        assertThat(event.command.orderId).isEqualTo(orderId)
    }

    @Test
    fun `FAILURE com payload nulo nao entrega o texto null ao mapper`() {
        val orderId = UUID.fromString("44444444-4444-4444-4444-444444444444")
        val resultId = UUID.fromString("55555555-5555-5555-5555-555555555555")
        val record = envelope(orderId, resultId, "FAILURE", "CUSTOMER_NOT_FOUND", null)
        val decoded = decoder.decode(ResultTopics.CUSTOMER, encode(record))
        assertThat(decoded.get("payload")).isNull()
        val event = mapper.toEvent(ResultTopics.CUSTOMER, decoded)
        assertThat(event.command.enrichment.outcome).isEqualTo(EnrichmentOutcome.FAILURE)
        assertThat(event.command.enrichment.failureCode).isEqualTo("CUSTOMER_NOT_FOUND")
        assertThat(event.command.enrichment.customer).isNull()
    }

    private fun envelope(
        orderId: UUID,
        resultId: UUID,
        outcome: String,
        failureReason: String?,
        payload: GenericRecord?,
    ): GenericRecord = GenericData.Record(schema).also {
        it.put("orderId", orderId.toString())
        it.put("resultId", resultId.toString())
        it.put("workflowTaskId", "task-9")
        it.put("attempt", 1)
        it.put("outcome", outcome)
        it.put("occurredAt", OCCURRED_AT)
        it.put("failureReason", failureReason)
        it.put("payload", payload)
    }

    private fun recordBranch(field: String): Schema =
        schema.getField(field).schema().types.first { it.type == Schema.Type.RECORD }

    private fun encode(record: GenericRecord): ByteArray {
        val body = ByteArrayOutputStream()
        val encoder = EncoderFactory.get().binaryEncoder(body, null)
        GenericDatumWriter<GenericRecord>(schema).write(record, encoder)
        encoder.flush()
        val out = ByteArrayOutputStream()
        out.write(0)
        out.write(ByteBuffer.allocate(LONG_BYTES).putLong(SCHEMA_ID).array())
        out.write(body.toByteArray())
        return out.toByteArray()
    }

    private fun schemaFile(): File {
        val name = "customer-enrichment-result.avsc"
        val relative = "src/main/resources/avro/$name"
        val candidates = listOf(
            File("../customers/$relative"),
            File("customers/$relative"),
            File("app/customers/$relative"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("avsc do Customers ausente a partir de ${File(".").absolutePath}")
    }

    companion object {
        private const val SCHEMA_ID = 9L
        private const val LONG_BYTES = 8
        private const val OCCURRED_AT = 1_765_800_000_000L
    }
}
