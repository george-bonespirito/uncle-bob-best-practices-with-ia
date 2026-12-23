package com.bonespirito.products.application

import com.bonespirito.products.domain.Sku
import java.util.UUID

/** Task `product-enrichment` já retirada da fila do Conductor. */
data class ProductTask(
    val taskId: String,
    val workflowInstanceId: String,
    val workflowTaskId: String,
    val attempt: Int,
    val orderId: UUID,
    val skus: List<Sku>,
)

enum class TaskReport { COMPLETED, FAILED, FAILED_WITH_TERMINAL_ERROR }

/** Porta do Conductor. O caso de uso não vê HTTP. */
interface ConductorTasks {
    fun poll(): ProductTask?

    fun report(task: ProductTask, status: TaskReport)
}
