package com.bonespirito.pricing.infra.avro

import com.bonespirito.pricing.application.PublishedResult
import com.bonespirito.pricing.infra.registry.SchemaCatalog
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.apache.avro.generic.GenericRecord

/** Codifica o envelope com o `.avsc` versionado. Campo nulo fica nulo no Avro, não o texto "null". */
class PricingResultCodec(
    private val schemas: SchemaCatalog,
) {
    private val text: String = requireNotNull(
        javaClass.getResourceAsStream(SCHEMA_PATH),
    ) { SCHEMA_PATH }.bufferedReader().use { it.readText() }

    private val schema: Schema = Schema.Parser().parse(text)

    private val payloadSchema: Schema = schema.getField("payload").schema().types
        .first { it.type == Schema.Type.RECORD }

    private val arraySchema: Schema = payloadSchema.getField("unitPrices").schema()

    private val lineSchema: Schema = arraySchema.elementType

    fun schemaText(): String = text

    fun bytes(result: PublishedResult): ByteArray {
        val id = schemas.globalId(text)
        return AvroWire.encode(schema, record(result), id)
    }

    private fun record(result: PublishedResult): GenericRecord {
        val key = result.key
        val encoded = GenericData.Record(schema)
        encoded.put("orderId", key.orderId.toString())
        encoded.put("resultId", key.resultId.toString())
        encoded.put("workflowTaskId", key.workflowTaskId)
        encoded.put("attempt", key.attempt)
        encoded.put("outcome", outcome(result))
        encoded.put("occurredAt", key.occurredAt.toEpochMilli())
        encoded.put("failureReason", failure(result))
        encoded.put("payload", payload(result))
        return encoded
    }

    private fun outcome(result: PublishedResult): String = when (result) {
        is PublishedResult.Success -> OUTCOME_SUCCESS
        is PublishedResult.Failure -> OUTCOME_FAILURE
    }

    private fun failure(result: PublishedResult): String? = when (result) {
        is PublishedResult.Success -> null
        is PublishedResult.Failure -> result.failureReason
    }

    private fun payload(result: PublishedResult): GenericRecord? = when (result) {
        is PublishedResult.Failure -> null
        is PublishedResult.Success -> GenericData.Record(payloadSchema).also { body ->
            val rows = GenericData.Array<GenericRecord>(result.lines.size, arraySchema)
            result.lines.forEach { line ->
                val row = GenericData.Record(lineSchema)
                row.put("sku", line.sku)
                row.put("unitPrice", line.unitPrice)
                row.put("currency", line.currency)
                rows.add(row)
            }
            body.put("unitPrices", rows)
        }
    }

    companion object {
        const val SCHEMA_PATH = "/avro/pricing-enrichment-result.avsc"
        const val OUTCOME_SUCCESS = "SUCCESS"
        const val OUTCOME_FAILURE = "FAILURE"
    }
}
