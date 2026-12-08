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
 * Função pura: não grava, não lê relógio e não conhece staging.
 * [decideDataEnrichment] separa aplicado, ignorado e inválido. Payload
 * inválido não conta como tratado: o caso de uso falha e não grava.
 * Onde o "SUCCESS já aplicado" fica persistido é decisão do DE-3 (seção 4).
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

/** Por que um SUCCESS não entra no Order. Não é resultado atrasado. */
enum class InvalidEnrichment {
    CUSTOMER_SNAPSHOT_MISSING,
    PRODUCT_LINE_MISSING,
    PRICE_LINE_MISSING,
}

sealed interface EnrichmentDecision {
    data class Applied(val order: OrderEnrichment) : EnrichmentDecision
    data object Ignored : EnrichmentDecision
    data class Invalid(val reason: InvalidEnrichment) : EnrichmentDecision
}

fun initialTasks(): Map<EnrichmentTask, AppliedTask> =
    EnrichmentTask.entries.associateWith { AppliedTask() }

fun applyDataEnrichment(order: OrderEnrichment, result: EnrichmentResult): OrderEnrichment =
    when (val decision = decideDataEnrichment(order, result)) {
        is EnrichmentDecision.Applied -> decision.order
        EnrichmentDecision.Ignored, is EnrichmentDecision.Invalid -> order
    }

fun decideDataEnrichment(order: OrderEnrichment, result: EnrichmentResult): EnrichmentDecision =
    if (!acceptsEnrichment(order.status) || successAlreadyApplied(order, result.task)) {
        EnrichmentDecision.Ignored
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

private fun applySuccess(order: OrderEnrichment, result: EnrichmentResult): EnrichmentDecision {
    val reason = invalidSuccess(order, result)
    val written = if (reason == null) writePayload(order, result) else null
    if (reason != null || written == null) {
        val missing = reason ?: InvalidEnrichment.CUSTOMER_SNAPSHOT_MISSING
        return EnrichmentDecision.Invalid(missing)
    }
    val tasks = written.tasks + (result.task to AppliedTask(successApplied = true, missingMasterData = false))
    val desired = if (pendingMissing(tasks)) AWAITING_MASTER_DATA else PROCESSING
    return EnrichmentDecision.Applied(written.copy(tasks = tasks, status = moveOrderStatus(written.status, desired)))
}

private fun invalidSuccess(order: OrderEnrichment, result: EnrichmentResult): InvalidEnrichment? {
    val missingLine = order.items.any { item ->
        when (result.task) {
            EnrichmentTask.CUSTOMER -> false
            EnrichmentTask.PRODUCT -> result.products.none { it.sku == item.sku }
            EnrichmentTask.PRICING -> result.prices.none { it.sku == item.sku }
        }
    }
    return when (result.task) {
        EnrichmentTask.CUSTOMER ->
            if (result.customer == null) InvalidEnrichment.CUSTOMER_SNAPSHOT_MISSING else null
        EnrichmentTask.PRODUCT ->
            if (missingLine) InvalidEnrichment.PRODUCT_LINE_MISSING else null
        EnrichmentTask.PRICING ->
            if (missingLine) InvalidEnrichment.PRICE_LINE_MISSING else null
    }
}

private fun writePayload(order: OrderEnrichment, result: EnrichmentResult): OrderEnrichment? =
    when (result.task) {
        EnrichmentTask.CUSTOMER -> result.customer?.let { order.copy(customerSnapshot = it) }
        EnrichmentTask.PRODUCT -> order.copy(items = applyProductLines(order.items, result.products))
        EnrichmentTask.PRICING -> order.copy(items = applyPriceLines(order.items, result.prices))
    }

private fun applyFailure(order: OrderEnrichment, result: EnrichmentResult): EnrichmentDecision =
    if (result.failureCode != missingMasterDataCode(result.task)) {
        EnrichmentDecision.Ignored
    } else {
        val tasks = order.tasks + (result.task to AppliedTask(successApplied = false, missingMasterData = true))
        EnrichmentDecision.Applied(
            order.copy(tasks = tasks, status = moveOrderStatus(order.status, AWAITING_MASTER_DATA)),
        )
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
