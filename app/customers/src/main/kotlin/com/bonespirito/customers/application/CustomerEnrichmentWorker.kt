package com.bonespirito.customers.application

import com.bonespirito.customers.domain.policy.CustomerEnrichment
import com.bonespirito.customers.domain.policy.enrichCustomer
import java.time.Instant

/**
 * Poll, regra pura, publicação e só então o report.
 * Publicar antes de reportar: se o Kafka falha, a task volta como FAILED.
 */
class CustomerEnrichmentWorker(
    private val conductor: ConductorTasks,
    private val catalog: CustomerCatalog,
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

    fun process(task: CustomerTask) {
        val enrichment = lookup(task) ?: return
        val result = envelope(task, enrichment)
        if (!send(task, result)) {
            return
        }
        conductor.report(task, reportOf(enrichment))
    }

    @Suppress("TooGenericExceptionCaught")
    private fun lookup(task: CustomerTask): CustomerEnrichment? =
        try {
            enrichCustomer(catalog.find(task.customerId))
        } catch (error: Exception) {
            onTechnical(error)
            conductor.report(task, TaskReport.FAILED)
            null
        }

    @Suppress("TooGenericExceptionCaught")
    private fun send(task: CustomerTask, result: PublishedResult): Boolean =
        try {
            publisher.publish(result)
            true
        } catch (error: Exception) {
            onTechnical(error)
            conductor.report(task, TaskReport.FAILED)
            false
        }

    private fun envelope(task: CustomerTask, enrichment: CustomerEnrichment): PublishedResult {
        val key = ResultKey(
            orderId = task.orderId,
            resultId = ids.of(task.workflowTaskId, task.attempt),
            workflowTaskId = task.workflowTaskId,
            attempt = task.attempt,
            occurredAt = clock(),
        )
        return when (enrichment) {
            is CustomerEnrichment.Enriched -> PublishedResult.Success(
                key = key,
                legalName = enrichment.snapshot.name,
                document = enrichment.snapshot.document.digits,
                defaultDeliveryAddressId = enrichment.snapshot.defaultDeliveryAddress.id,
            )
            CustomerEnrichment.CustomerNotFound -> PublishedResult.Failure(
                key = key,
                failureReason = CUSTOMER_NOT_FOUND,
            )
        }
    }

    private fun reportOf(enrichment: CustomerEnrichment): TaskReport = when (enrichment) {
        is CustomerEnrichment.Enriched -> TaskReport.COMPLETED
        CustomerEnrichment.CustomerNotFound -> TaskReport.FAILED_WITH_TERMINAL_ERROR
    }

    companion object {
        const val CUSTOMER_NOT_FOUND = "CUSTOMER_NOT_FOUND"
    }
}
