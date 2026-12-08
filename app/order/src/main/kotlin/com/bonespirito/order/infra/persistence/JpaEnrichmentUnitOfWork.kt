package com.bonespirito.order.infra.persistence

import com.bonespirito.order.application.OrderNotFound
import com.bonespirito.order.application.OrderVersionConflict
import com.bonespirito.order.application.ResultAlreadyApplied
import com.bonespirito.order.application.port.EnrichmentUnitOfWork
import com.bonespirito.order.application.port.LoadedEnrichment
import com.bonespirito.order.domain.CustomerSnapshot
import com.bonespirito.order.domain.Order
import com.bonespirito.order.domain.ProductSnapshot
import com.bonespirito.order.domain.policy.AppliedTask
import com.bonespirito.order.domain.policy.CustomerSnapshotData
import com.bonespirito.order.domain.policy.EnrichmentTask
import com.bonespirito.order.domain.policy.ItemEnrichment
import com.bonespirito.order.domain.policy.OrderEnrichment
import com.bonespirito.order.domain.policy.PriceSnapshot
import com.bonespirito.order.domain.policy.ProductSnapshotData
import com.bonespirito.order.domain.policy.initialTasks
import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.sql.SQLException
import java.util.ArrayDeque
import java.util.UUID

@Repository
class JpaEnrichmentUnitOfWork internal constructor(
    private val orders: SpringDataOrderRepository,
    private val tasks: SpringDataEnrichmentTaskRepository,
    private val results: SpringDataAppliedResultRepository,
) : EnrichmentUnitOfWork {

    override fun alreadyApplied(resultId: UUID): Boolean = results.existsById(resultId)

    override fun load(orderId: UUID): LoadedEnrichment? {
        val order = orders.findByIdWithItems(orderId) ?: return null
        return LoadedEnrichment(order.id, order.version, toState(order))
    }

    override fun commitApplied(
        loaded: LoadedEnrichment,
        next: OrderEnrichment,
        resultId: UUID,
        task: EnrichmentTask,
    ) {
        val managed = orders.findById(loaded.orderId).orElseThrow { OrderNotFound(loaded.orderId) }
        if (managed.version != loaded.version) {
            throw OrderVersionConflict(loaded.orderId)
        }
        write(managed, next)
        saveTasks(loaded.orderId, next)
        flushOrder(managed)
        remember(resultId, loaded.orderId, task)
    }

    override fun commitIgnored(orderId: UUID, resultId: UUID, task: EnrichmentTask) {
        remember(resultId, orderId, task)
    }

    private fun flushOrder(order: Order) {
        try {
            orders.saveAndFlush(order)
        } catch (conflict: OptimisticLockingFailureException) {
            throw OrderVersionConflict(order.id, conflict)
        } catch (duplicate: DataIntegrityViolationException) {
            // A chave da task nasce no primeiro resultado. Documento longo
            // e preço fora da escala não são essa corrida e sobem como estão.
            throw if (isEnrichmentTaskKey(duplicate)) OrderVersionConflict(order.id, duplicate) else duplicate
        }
    }

    private fun remember(resultId: UUID, orderId: UUID, task: EnrichmentTask) {
        try {
            requireFresh(resultId)
            results.saveAndFlush(AppliedProcessingResultEntity(resultId, orderId, task.name))
        } catch (duplicate: DataIntegrityViolationException) {
            throw if (results.existsById(resultId)) ResultAlreadyApplied(resultId) else duplicate
        }
    }

    private fun requireFresh(resultId: UUID) {
        if (results.existsById(resultId)) {
            throw ResultAlreadyApplied(resultId)
        }
    }

    private fun saveTasks(orderId: UUID, next: OrderEnrichment) {
        val existing = tasks.findByOrderId(orderId).associateBy { it.id.task }
        next.tasks.forEach { (task, applied) ->
            val row = existing[task.name]
            if (row == null) {
                tasks.save(EnrichmentTaskStateEntity(EnrichmentTaskKey(orderId, task.name), applied))
            } else {
                row.successApplied = applied.successApplied
                row.missingMasterData = applied.missingMasterData
            }
        }
    }

    private fun write(order: Order, next: OrderEnrichment) {
        order.status = next.status
        order.customerSnapshot = next.customerSnapshot?.let {
            CustomerSnapshot(it.legalName, it.document, it.defaultDeliveryAddressId)
        }
        val bySku = next.items.associateBy { it.sku }
        order.items.forEach { item ->
            val state = bySku[item.sku] ?: return@forEach
            item.productSnapshot = state.product?.let { ProductSnapshot(it.name, it.category) }
            item.unitPrice = state.price?.unitPrice
            item.currency = state.price?.currency
            item.fulfillmentStatus = state.fulfillmentStatus
            item.notFulfilledReason = state.notFulfilledReason
        }
    }

    private fun toState(order: Order): OrderEnrichment {
        val stored = tasks.findByOrderId(order.id).associateBy { EnrichmentTask.valueOf(it.id.task) }
        return OrderEnrichment(
            status = order.status,
            customerSnapshot = order.customerSnapshot.toData(),
            items = order.items.map { it.toData() },
            tasks = initialTasks().mapValues { (task, fresh) ->
                stored[task]?.let { AppliedTask(it.successApplied, it.missingMasterData) } ?: fresh
            },
        )
    }
}

@Entity
@Table(name = "enrichment_task_state")
class EnrichmentTaskStateEntity(
    @EmbeddedId
    val id: EnrichmentTaskKey,
    applied: AppliedTask,
) {
    @Column(name = "success_applied")
    var successApplied: Boolean = applied.successApplied

    @Column(name = "missing_master_data")
    var missingMasterData: Boolean = applied.missingMasterData
}

@Embeddable
data class EnrichmentTaskKey(
    @Column(name = "order_id")
    val orderId: UUID = UUID(0, 0),
    @Column(name = "task", length = 16)
    val task: String = "",
)

@Entity
@Table(name = "applied_processing_result")
class AppliedProcessingResultEntity(
    @Id
    @Column(name = "result_id")
    val resultId: UUID,
    @Column(name = "order_id")
    val orderId: UUID,
    @Column(length = 16)
    val task: String,
)

internal interface SpringDataEnrichmentTaskRepository : JpaRepository<EnrichmentTaskStateEntity, EnrichmentTaskKey> {
    @Query("select t from EnrichmentTaskStateEntity t where t.id.orderId = :orderId")
    fun findByOrderId(@Param("orderId") orderId: UUID): List<EnrichmentTaskStateEntity>
}

internal interface SpringDataAppliedResultRepository : JpaRepository<AppliedProcessingResultEntity, UUID>

private const val TASK_STATE = "enrichment_task_state"
private const val UNIQUE_VIOLATION = "23505"

private fun isEnrichmentTaskKey(error: Throwable): Boolean {
    val frames = causalFrames(error)
    val unique = frames.any { (it as? SQLException)?.sqlState == UNIQUE_VIOLATION }
    val taskKey = frames.any { it.message.orEmpty().contains(TASK_STATE, ignoreCase = true) }
    return unique && taskKey
}

private fun causalFrames(error: Throwable): List<Throwable> {
    val frames = ArrayList<Throwable>()
    val pending = ArrayDeque<Throwable>()
    pending.add(error)
    while (pending.isNotEmpty()) {
        val frame = pending.removeFirst()
        if (frame in frames) continue
        frames.add(frame)
        frame.cause?.let { pending.add(it) }
        (frame as? SQLException)?.nextException?.let { pending.add(it) }
    }
    return frames
}

private fun CustomerSnapshot?.toData(): CustomerSnapshotData? {
    val name = this?.legalName
    val document = this?.document
    val addressId = this?.defaultDeliveryAddressId
    return if (name != null && document != null && addressId != null) {
        CustomerSnapshotData(name, document, addressId)
    } else {
        null
    }
}

private fun com.bonespirito.order.domain.OrderItem.toData(): ItemEnrichment {
    val product = productSnapshot
    val price = unitPrice
    val priceCurrency = currency
    return ItemEnrichment(
        sku = sku,
        product = if (product?.name != null && product.category != null) {
            ProductSnapshotData(product.name, product.category)
        } else {
            null
        },
        price = if (price != null && priceCurrency != null) PriceSnapshot(price, priceCurrency) else null,
        fulfillmentStatus = fulfillmentStatus,
        notFulfilledReason = notFulfilledReason,
    )
}
