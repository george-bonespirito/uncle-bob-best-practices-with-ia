package com.bonespirito.order.application.port

import com.bonespirito.order.application.ProcessingResultCommand
import java.time.Instant
import java.util.UUID

/**
 * Fila `order_update_event` (ADR order/0021). O adapter fica em infra.
 * A dedupe é o `resultId` único na gravação: o segundo insert não é erro.
 */
interface OrderUpdateQueue {
    /** @return false quando o `resultId` já está na fila. Não lança. */
    fun enqueue(event: UpdateEvent): Boolean

    /** Reivindica uma linha PENDING com `FOR UPDATE SKIP LOCKED`. */
    fun claim(): ClaimedUpdate?

    fun close(resultId: UUID, attempts: Int)

    fun fail(resultId: UUID, reason: String)

    /** Devolve a linha reivindicada para PENDING, sem zerar as tentativas. */
    fun release(resultId: UUID)

    /** A mesma linha FAILED volta para PENDING. A dedupe não atrapalha. */
    fun requeue(resultId: UUID)

    fun find(resultId: UUID): UpdateLine?
}

data class UpdateEvent(
    val command: ProcessingResultCommand,
    val occurredAt: Instant,
    val attempt: Int,
)

data class ClaimedUpdate(
    val command: ProcessingResultCommand,
    val applyAttempts: Int,
)

enum class UpdateLineStatus { PENDING, CLAIMED, DONE, FAILED }

data class UpdateLine(
    val resultId: UUID,
    val status: UpdateLineStatus,
    val applyAttempts: Int,
    val failureDetail: String?,
)
