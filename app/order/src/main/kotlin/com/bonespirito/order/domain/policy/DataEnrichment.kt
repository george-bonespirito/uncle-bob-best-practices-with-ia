package com.bonespirito.order.domain.policy

import com.bonespirito.order.domain.FulfillmentStatus
import com.bonespirito.order.domain.NotFulfilledReason
import com.bonespirito.order.domain.OrderStatus
import com.bonespirito.order.domain.OrderStatus.AWAITING_MASTER_DATA
import com.bonespirito.order.domain.OrderStatus.PROCESSING
import java.math.BigDecimal
import java.util.UUID

/**
 * O que um resultado da Data Enrichment muda no Order (ADR order/0021).
 * Função pura: não grava, não lê relógio e não conhece staging. Quem persiste
 * o efeito, inclusive o "SUCCESS já aplicado" por task, é o DE-3. As colunas
 * estão na V6.
 */
const val CUSTOMER_NOT_FOUND = "CUSTOMER_NOT_FOUND"
const val PRODUCT_NOT_FOUND = "PRODUCT_NOT_FOUND"
const val PRICE_NOT_FOUND = "PRICE_NOT_FOUND"

enum class EnrichmentTask { CUSTOMER, PRODUCT, PRICING }

enum class EnrichmentOutcome { SUCCESS, FAILURE }

/** ACTIVE segue; INACTIVE tira o item (ADR order/0012). Não é o enum do MS Products. */
enum class EnrichedProductStatus { ACTIVE, INACTIVE }

data class CustomerSnapshotData(
    val legalName: String,
    val document: String,
    val defaultDeliveryAddressId: UUID,
)

data class ProductSnapshotData(val name: String, val category: String)

data class PriceSnapshot(val unitPrice: BigDecimal, val currency: String)

data class ProductLine(val sku: String, val snapshot: ProductSnapshotData, val status: EnrichedProductStatus)

data class PriceLine(val sku: String, val price: PriceSnapshot)

data class AppliedTask(val successApplied: Boolean = false, val missingMasterData: Boolean = false)

data class ItemEnrichment(
    val sku: String,
    val product: ProductSnapshotData? = null,
    val price: PriceSnapshot? = null,
    val fulfillmentStatus: FulfillmentStatus? = null,
    val notFulfilledReason: NotFulfilledReason? = null,
)

data class OrderEnrichment(
    val status: OrderStatus,
    val customerSnapshot: CustomerSnapshotData? = null,
    val items: List<ItemEnrichment> = emptyList(),
    val tasks: Map<EnrichmentTask, AppliedTask> = initialTasks(),
)

data class EnrichmentResult(
    val task: EnrichmentTask,
    val outcome: EnrichmentOutcome,
    val failureCode: String? = null,
    val customer: CustomerSnapshotData? = null,
    val products: List<ProductLine> = emptyList(),
    val prices: List<PriceLine> = emptyList(),
)

fun initialTasks(): Map<EnrichmentTask, AppliedTask> =
    EnrichmentTask.entries.associateWith { AppliedTask() }

fun applyDataEnrichment(order: OrderEnrichment, result: EnrichmentResult): OrderEnrichment =
    if (!acceptsEnrichment(order.status) || successAlreadyApplied(order, result.task)) {
        order
    } else {
        when (result.outcome) {
            EnrichmentOutcome.SUCCESS -> applySuccess(order, result)
            EnrichmentOutcome.FAILURE -> applyFailure(order, result)
        }
    }

private fun acceptsEnrichment(status: OrderStatus): Boolean =
    status == PROCESSING || status == AWAITING_MASTER_DATA

private fun successAlreadyApplied(order: OrderEnrichment, task: EnrichmentTask): Boolean =
    order.tasks[task]?.successApplied == true

private fun applySuccess(order: OrderEnrichment, result: EnrichmentResult): OrderEnrichment {
    val written = writePayload(order, result) ?: return order
    val tasks = written.tasks + (result.task to AppliedTask(successApplied = true, missingMasterData = false))
    val desired = if (pendingMissing(tasks)) AWAITING_MASTER_DATA else PROCESSING
    return written.copy(tasks = tasks, status = moveOrderStatus(written.status, desired))
}

private fun writePayload(order: OrderEnrichment, result: EnrichmentResult): OrderEnrichment? =
    when (result.task) {
        EnrichmentTask.CUSTOMER -> result.customer?.let { order.copy(customerSnapshot = it) }
        EnrichmentTask.PRODUCT -> order.copy(items = applyProductLines(order.items, result.products))
        EnrichmentTask.PRICING -> order.copy(items = applyPriceLines(order.items, result.prices))
    }

private fun applyFailure(order: OrderEnrichment, result: EnrichmentResult): OrderEnrichment =
    if (result.failureCode != missingMasterDataCode(result.task)) {
        order
    } else {
        val tasks = order.tasks + (result.task to AppliedTask(successApplied = false, missingMasterData = true))
        order.copy(tasks = tasks, status = moveOrderStatus(order.status, AWAITING_MASTER_DATA))
    }

private fun missingMasterDataCode(task: EnrichmentTask): String = when (task) {
    EnrichmentTask.CUSTOMER -> CUSTOMER_NOT_FOUND
    EnrichmentTask.PRODUCT -> PRODUCT_NOT_FOUND
    EnrichmentTask.PRICING -> PRICE_NOT_FOUND
}

private fun pendingMissing(tasks: Map<EnrichmentTask, AppliedTask>): Boolean =
    EnrichmentTask.entries.any { tasks[it]?.missingMasterData == true }

private fun applyProductLines(items: List<ItemEnrichment>, lines: List<ProductLine>): List<ItemEnrichment> =
    items.map { item ->
        val line = lines.firstOrNull { it.sku == item.sku } ?: return@map item
        val (fulfillment, reason) = fulfillmentOf(line.status)
        item.copy(product = line.snapshot, fulfillmentStatus = fulfillment, notFulfilledReason = reason)
    }

private fun fulfillmentOf(status: EnrichedProductStatus): Pair<FulfillmentStatus, NotFulfilledReason?> =
    when (status) {
        EnrichedProductStatus.ACTIVE -> FulfillmentStatus.FULFILLED to null
        EnrichedProductStatus.INACTIVE -> FulfillmentStatus.NOT_FULFILLED to NotFulfilledReason.PRODUCT_INACTIVE
    }

private fun applyPriceLines(items: List<ItemEnrichment>, lines: List<PriceLine>): List<ItemEnrichment> =
    items.map { item ->
        val line = lines.firstOrNull { it.sku == item.sku } ?: return@map item
        item.copy(price = line.price)
    }
