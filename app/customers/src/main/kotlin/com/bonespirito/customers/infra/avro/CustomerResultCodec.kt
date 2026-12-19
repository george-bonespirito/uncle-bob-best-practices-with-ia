package com.bonespirito.customers.infra.avro

import com.bonespirito.customers.application.PublishedResult
import com.bonespirito.customers.infra.registry.SchemaCatalog
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.apache.avro.generic.GenericRecord

/** Codifica o envelope com o `.avsc` versionado. Campo nulo fica nulo no Avro, não o texto "null". */
class CustomerResultCodec(
    private val schemas: SchemaCatalog,
) {
    private val text: String = requireNotNull(
        javaClass.getResourceAsStream(SCHEMA_PATH),
    ) { SCHEMA_PATH }.bufferedReader().use { it.readText() }

    private val schema: Schema = Schema.Parser().parse(text)

    private val payloadSchema: Schema = schema.getField("payload").schema().types
        .first { it.type == Schema.Type.RECORD }

    fun schemaText(): String = text

    fun bytes(result: PublishedResult): ByteArray {
        val id = schemas.globalId(text)
        return AvroWire.encode(schema, record(result), id)
    }

    private fun record(result: PublishedResult): GenericRecord {
        val key = result.key
        val record = GenericData.Record(schema)
        record.put("orderId", key.orderId.toString())
        record.put("resultId", key.resultId.toString())
        record.put("workflowTaskId", key.workflowTaskId)
        record.put("attempt", key.attempt)
        record.put("outcome", outcome(result))
        record.put("occurredAt", key.occurredAt.toEpochMilli())
        record.put("failureReason", failure(result))
        record.put("payload", payload(result))
        return record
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
        is PublishedResult.Success -> GenericData.Record(payloadSchema).also {
            it.put("legalName", result.legalName)
            it.put("document", result.document)
            it.put("defaultDeliveryAddressId", result.defaultDeliveryAddressId.toString())
        }
    }

    companion object {
        const val SCHEMA_PATH = "/avro/customer-enrichment-result.avsc"
        const val OUTCOME_SUCCESS = "SUCCESS"
        const val OUTCOME_FAILURE = "FAILURE"
    }
}
