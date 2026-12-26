package com.bonespirito.pricing.application

import com.bonespirito.pricing.domain.Sku
import com.bonespirito.pricing.domain.policy.PricingEnrichment
import com.bonespirito.pricing.domain.policy.enrichPrice
import java.time.Instant

/**
 * Poll, regra pura, publicação e só então o report.
 * Publicar antes de reportar: se o Kafka falha, a task volta como FAILED.
 * Um SKU sem preço publica FAILURE e não leva o preço dos outros.
 */
class PricingEnrichmentWorker(
    private val conductor: ConductorTasks,
    private val catalog: PriceCatalog,
    private val publisher: ResultPublisher,
    private val clock: () -> Instant = Instant::now,
    private val ids: ResultIds = ResultIds(),
    private val onTechnical: (Throwable) -> Unit = {},
) {
    fun pollOnce(): Boolean {
        val task = conductor.poll() ?: return false
        process(task)
        return true
    }

    fun process(task: PricingTask) {
        val lookup = lookup(task) ?: return
        val result = envelope(task, lookup)
        if (!send(task, result)) {
            return
        }
        conductor.report(task, reportOf(lookup))
    }

    @Suppress("TooGenericExceptionCaught")
    private fun lookup(task: PricingTask): Lookup? =
        try {
            val lines = ArrayList<UnitPriceLine>()
            var missing = false
            for (sku in task.skus.distinct()) {
                when (val enrichment = enrichPrice(sku, catalog::find)) {
                    is PricingEnrichment.Enriched -> lines += line(sku, enrichment)
                    PricingEnrichment.PriceNotFound -> missing = true
                }
            }
            if (missing) Lookup.Missing else Lookup.Ready(lines)
        } catch (error: Exception) {
            onTechnical(error)
            conductor.report(task, TaskReport.FAILED)
            null
        }

    @Suppress("TooGenericExceptionCaught")
    private fun send(task: PricingTask, result: PublishedResult): Boolean =
        try {
            publisher.publish(result)
            true
        } catch (error: Exception) {
            onTechnical(error)
            conductor.report(task, TaskReport.FAILED)
            false
        }

    private fun envelope(task: PricingTask, lookup: Lookup): PublishedResult {
        val key = ResultKey(
            orderId = task.orderId,
            resultId = ids.of(task.workflowTaskId, task.attempt),
            workflowTaskId = task.workflowTaskId,
            attempt = task.attempt,
            occurredAt = clock(),
        )
        return when (lookup) {
            is Lookup.Ready -> PublishedResult.Success(key, lookup.lines)
            Lookup.Missing -> PublishedResult.Failure(key, PRICE_NOT_FOUND)
        }
    }

    private fun reportOf(lookup: Lookup): TaskReport = when (lookup) {
        is Lookup.Ready -> TaskReport.COMPLETED
        Lookup.Missing -> TaskReport.FAILED_WITH_TERMINAL_ERROR
    }

    private fun line(sku: Sku, enrichment: PricingEnrichment.Enriched) = UnitPriceLine(
        sku = sku.value,
        unitPrice = enrichment.unitPrice.amount.toPlainString(),
        currency = enrichment.unitPrice.currency.code,
    )

    private sealed interface Lookup {
        data class Ready(val lines: List<UnitPriceLine>) : Lookup
        data object Missing : Lookup
    }

    companion object {
        const val PRICE_NOT_FOUND = "PRICE_NOT_FOUND"
    }
}
