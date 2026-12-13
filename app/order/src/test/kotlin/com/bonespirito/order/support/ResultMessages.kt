package com.bonespirito.order.support

import org.apache.avro.Schema
import org.apache.avro.SchemaBuilder
import org.apache.avro.generic.GenericData
import org.apache.avro.generic.GenericDatumWriter
import org.apache.avro.generic.GenericRecord
import org.apache.avro.io.EncoderFactory
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.time.Instant
import java.util.UUID

/** Schemas dos três tópicos, só no teste. O registry simulado entrega estes textos. */
object ResultMessages {
    const val CUSTOMER_ID = 1L
    const val PRODUCT_ID = 2L
    const val PRICING_ID = 3L

    private val customerSnapshot: Schema = SchemaBuilder.record("CustomerSnapshot")
        .namespace("test.result")
        .fields()
        .requiredString("legalName")
        .requiredString("document")
        .requiredString("defaultDeliveryAddressId")
        .endRecord()

    private val productLine: Schema = SchemaBuilder.record("ProductSnapshotLine")
        .namespace("test.result")
        .fields()
        .requiredString("sku")
        .requiredString("name")
        .requiredString("category")
        .requiredString("status")
        .endRecord()

    private val priceLine: Schema = SchemaBuilder.record("UnitPriceLine")
        .namespace("test.result")
        .fields()
        .requiredString("sku")
        .requiredString("unitPrice")
        .requiredString("currency")
        .endRecord()

    val customer: Schema = envelope("CustomerEnrichmentResult", customerSnapshot)
    val product: Schema = envelope("ProductEnrichmentResult", productArray("productSnapshots", productLine))
    val pricing: Schema = envelope("PricingEnrichmentResult", productArray("unitPrices", priceLine))

    fun customer(orderId: UUID, resultId: UUID, legalName: String, addressId: UUID): GenericRecord {
        val body = GenericData.Record(customerSnapshot).also {
            it.put("legalName", legalName)
            it.put("document", "12345678901")
            it.put("defaultDeliveryAddressId", addressId.toString())
        }
        return envelope(customer, fields(orderId, resultId), body)
    }

    fun customerFailure(orderId: UUID, resultId: UUID, failureReason: String): GenericRecord =
        envelope(customer, fields(orderId, resultId, outcome = "FAILURE", failureReason = failureReason), null)

    fun product(orderId: UUID, resultId: UUID, sku: String, name: String): GenericRecord {
        val line = GenericData.Record(productLine).also {
            it.put("sku", sku)
            it.put("name", name)
            it.put("category", "Cat")
            it.put("status", "ACTIVE")
        }
        return envelope(
            product,
            fields(orderId, resultId, at = Instant.parse("2026-12-11T00:00:01Z")),
            lines(product, "productSnapshots", line),
        )
    }

    fun pricing(orderId: UUID, resultId: UUID, sku: String, unitPrice: String): GenericRecord {
        val line = GenericData.Record(priceLine).also {
            it.put("sku", sku)
            it.put("unitPrice", unitPrice)
            it.put("currency", "BRL")
        }
        return envelope(
            pricing,
            fields(orderId, resultId, at = Instant.parse("2026-12-11T00:00:02Z")),
            lines(pricing, "unitPrices", line),
        )
    }

    fun encode(schemaId: Long, record: GenericRecord): ByteArray {
        val body = ByteArrayOutputStream()
        val encoder = EncoderFactory.get().binaryEncoder(body, null)
        GenericDatumWriter<GenericRecord>(record.schema).write(record, encoder)
        encoder.flush()
        val out = ByteArrayOutputStream()
        out.write(0)
        out.write(ByteBuffer.allocate(LONG_BYTES).putLong(schemaId).array())
        out.write(body.toByteArray())
        return out.toByteArray()
    }

    private fun envelope(name: String, payload: Schema): Schema =
        SchemaBuilder.record(name).namespace("test.result").fields()
            .requiredString("orderId")
            .requiredString("resultId")
            .requiredString("workflowTaskId")
            .requiredInt("attempt")
            .requiredString("outcome")
            .requiredLong("occurredAt")
            .name("failureReason").type().nullable().stringType().noDefault()
            .name("payload").type().unionOf().nullType().and().type(payload).endUnion().nullDefault()
            .endRecord()

    private fun lines(envelope: Schema, field: String, line: GenericRecord): GenericRecord {
        val bodySchema = envelope.getField("payload").schema().types[1]
        val arraySchema = bodySchema.getField(field).schema()
        val list = GenericData.Array<GenericRecord>(arraySchema, listOf(line))
        return GenericData.Record(bodySchema).also { it.put(field, list) }
    }

    private fun productArray(field: String, line: Schema): Schema =
        SchemaBuilder.record(field.replaceFirstChar { it.uppercase() }).namespace("test.result").fields()
            .name(field).type().array().items(line).noDefault()
            .endRecord()

    private fun fields(
        orderId: UUID,
        resultId: UUID,
        outcome: String = "SUCCESS",
        failureReason: String? = null,
        at: Instant = Instant.parse("2026-12-11T00:00:00Z"),
    ) = Envelope(orderId, resultId, outcome, failureReason, at)

    private fun envelope(schema: Schema, fields: Envelope, payload: Any?): GenericRecord =
        GenericData.Record(schema).also {
            it.put("orderId", fields.orderId.toString())
            it.put("resultId", fields.resultId.toString())
            it.put("workflowTaskId", "task-1")
            it.put("attempt", 1)
            it.put("outcome", fields.outcome)
            it.put("occurredAt", fields.at.toEpochMilli())
            it.put("failureReason", fields.failureReason)
            it.put("payload", payload)
        }

    private data class Envelope(
        val orderId: UUID,
        val resultId: UUID,
        val outcome: String,
        val failureReason: String?,
        val at: Instant,
    )

    private const val LONG_BYTES = 8
}
