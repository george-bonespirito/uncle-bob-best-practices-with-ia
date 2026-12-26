package com.bonespirito.pricing.application

import com.bonespirito.pricing.domain.Sku
import java.util.UUID

/** Task `pricing` já retirada da fila do Conductor. */
data class PricingTask(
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
    fun poll(): PricingTask?

    fun report(task: PricingTask, status: TaskReport)
}
