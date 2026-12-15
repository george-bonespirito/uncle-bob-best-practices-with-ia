package com.bonespirito.customers.application

import java.util.UUID

/** Task `customer-enrichment` já retirada da fila do Conductor. */
data class CustomerTask(
    val taskId: String,
    val workflowInstanceId: String,
    val workflowTaskId: String,
    val attempt: Int,
    val orderId: UUID,
    val customerId: UUID,
)

enum class TaskReport { COMPLETED, FAILED, FAILED_WITH_TERMINAL_ERROR }

/** Porta do Conductor. O caso de uso não vê HTTP. */
interface ConductorTasks {
    fun poll(): CustomerTask?

    fun report(task: CustomerTask, status: TaskReport)
}
