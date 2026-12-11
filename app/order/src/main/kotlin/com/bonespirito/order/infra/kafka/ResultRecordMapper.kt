package com.bonespirito.order.infra.kafka

import com.bonespirito.order.application.ProcessingResultCommand
import com.bonespirito.order.application.port.UpdateEvent
import com.bonespirito.order.domain.policy.CustomerSnapshotData
import com.bonespirito.order.domain.policy.EnrichmentOutcome
import com.bonespirito.order.domain.policy.EnrichmentResult
import com.bonespirito.order.domain.policy.EnrichmentTask
import com.bonespirito.order.domain.policy.EnrichedProductStatus
import com.bonespirito.order.domain.policy.PriceLine
import com.bonespirito.order.domain.policy.PriceSnapshot
import com.bonespirito.order.domain.policy.ProductLine
import com.bonespirito.order.domain.policy.ProductSnapshotData
import org.apache.avro.generic.GenericRecord
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * O `stepType` sai do tópico, não do payload (ADR raiz 0004).
 * O JSON neutro é o [EnrichmentResult], gravado pelo adapter da fila.
 */
class ResultRecordMapper {
    fun toEvent(topic: String, record: GenericRecord): UpdateEvent {
        val task = ResultTopics.task(topic)
        val outcome = outcome(record)
        val result = if (outcome == EnrichmentOutcome.FAILURE) {
            EnrichmentResult(task, outcome, failureCode = optional(record, "failureReason"))
        } else {
            success(task, payload(record))
        }
        return UpdateEvent(
            ProcessingResultCommand(uuid(record, "resultId"), uuid(record, "orderId"), result),
            Instant.ofEpochMilli(number(record, "occurredAt").toLong()),
            number(record, "attempt").toInt(),
        )
    }

    private fun success(task: EnrichmentTask, payload: GenericRecord): EnrichmentResult = when (task) {
        EnrichmentTask.CUSTOMER -> EnrichmentResult(task, EnrichmentOutcome.SUCCESS, customer = customer(payload))
        EnrichmentTask.PRODUCT -> EnrichmentResult(task, EnrichmentOutcome.SUCCESS, products = products(payload))
        EnrichmentTask.PRICING -> EnrichmentResult(task, EnrichmentOutcome.SUCCESS, prices = prices(payload))
    }

    private fun customer(payload: GenericRecord) = CustomerSnapshotData(
        legalName = text(payload, "legalName"),
        document = text(payload, "document"),
        defaultDeliveryAddressId = uuid(payload, "defaultDeliveryAddressId"),
    )

    private fun products(payload: GenericRecord): List<ProductLine> =
        rows(payload, "productSnapshots").map { row ->
            ProductLine(
                sku = text(row, "sku"),
                snapshot = ProductSnapshotData(text(row, "name"), text(row, "category")),
                status = EnrichedProductStatus.valueOf(text(row, "status")),
            )
        }

    private fun prices(payload: GenericRecord): List<PriceLine> =
        rows(payload, "unitPrices").map { row ->
            PriceLine(
                sku = text(row, "sku"),
                price = PriceSnapshot(BigDecimal(text(row, "unitPrice")), text(row, "currency")),
            )
        }

    private fun payload(record: GenericRecord): GenericRecord =
        record.get("payload") as? GenericRecord ?: throw ResultDeserializationException("payload")

    private fun rows(payload: GenericRecord, field: String): List<GenericRecord> {
        val value = payload.get(field) as? List<*> ?: throw ResultDeserializationException(field)
        return value.map { it as? GenericRecord ?: throw ResultDeserializationException(field) }
    }

    private fun outcome(record: GenericRecord): EnrichmentOutcome =
        runCatching { EnrichmentOutcome.valueOf(text(record, "outcome")) }
            .getOrElse { throw ResultDeserializationException("outcome", it) }

    private fun uuid(record: GenericRecord, field: String): UUID =
        runCatching { UUID.fromString(text(record, field)) }
            .getOrElse { throw ResultDeserializationException(field, it) }

    private fun text(record: GenericRecord, field: String): String = record.get(field).toString()

    private fun optional(record: GenericRecord, field: String): String? = record.get(field)?.toString()

    private fun number(record: GenericRecord, field: String): Number =
        record.get(field) as? Number ?: throw ResultDeserializationException(field)
}
