package com.bonespirito.products.application

import com.bonespirito.products.domain.Sku
import com.bonespirito.products.domain.policy.ProductEnrichment
import com.bonespirito.products.domain.policy.enrichProduct
import java.time.Instant

/**
 * Poll, regra pura, publicação e só então o report.
 * Publicar antes de reportar: se o Kafka falha, a task volta como FAILED.
 * Um SKU ausente publica FAILURE e não leva o snapshot dos outros.
 */
class ProductEnrichmentWorker(
    private val conductor: ConductorTasks,
    private val catalog: ProductCatalog,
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

    fun process(task: ProductTask) {
        val lookup = lookup(task) ?: return
        val result = envelope(task, lookup)
        if (!send(task, result)) {
            return
        }
        conductor.report(task, reportOf(lookup))
    }

    @Suppress("TooGenericExceptionCaught")
    private fun lookup(task: ProductTask): Lookup? =
        try {
            val lines = ArrayList<ProductSnapshotLine>()
            var missing = false
            for (sku in task.skus.distinct()) {
                when (val enrichment = enrichProduct(sku, catalog::find)) {
                    is ProductEnrichment.Enriched -> lines += line(sku, enrichment)
                    ProductEnrichment.ProductNotFound -> missing = true
                }
            }
            if (missing) Lookup.Missing else Lookup.Ready(lines)
        } catch (error: Exception) {
            onTechnical(error)
            conductor.report(task, TaskReport.FAILED)
            null
        }

    @Suppress("TooGenericExceptionCaught")
    private fun send(task: ProductTask, result: PublishedResult): Boolean =
        try {
            publisher.publish(result)
            true
        } catch (error: Exception) {
            onTechnical(error)
            conductor.report(task, TaskReport.FAILED)
            false
        }

    private fun envelope(task: ProductTask, lookup: Lookup): PublishedResult {
        val key = ResultKey(
            orderId = task.orderId,
            resultId = ids.of(task.workflowTaskId, task.attempt),
            workflowTaskId = task.workflowTaskId,
            attempt = task.attempt,
            occurredAt = clock(),
        )
        return when (lookup) {
            is Lookup.Ready -> PublishedResult.Success(key, lookup.lines)
            Lookup.Missing -> PublishedResult.Failure(key, PRODUCT_NOT_FOUND)
        }
    }

    private fun reportOf(lookup: Lookup): TaskReport = when (lookup) {
        is Lookup.Ready -> TaskReport.COMPLETED
        Lookup.Missing -> TaskReport.FAILED_WITH_TERMINAL_ERROR
    }

    private fun line(sku: Sku, enrichment: ProductEnrichment.Enriched) = ProductSnapshotLine(
        sku = sku.value,
        name = enrichment.snapshot.name,
        category = enrichment.snapshot.category,
        status = enrichment.snapshot.status.name,
    )

    private sealed interface Lookup {
        data class Ready(val lines: List<ProductSnapshotLine>) : Lookup
        data object Missing : Lookup
    }

    companion object {
        const val PRODUCT_NOT_FOUND = "PRODUCT_NOT_FOUND"
    }
}
