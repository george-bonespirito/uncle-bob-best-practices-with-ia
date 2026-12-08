package com.bonespirito.order.application

import com.bonespirito.order.application.port.ClaimedUpdate
import com.bonespirito.order.application.port.OrderUpdateQueue
import org.springframework.dao.TransientDataAccessException
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionOperations
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Pool da `order_update_event` (ADR order/0021, revisão de 2026-12-05).
 * Limite de 3 reivindicações e intervalo 0: a linha volta para a fila
 * e a próxima reivindicação a pega, sem espera. Nada daqui vai ao DLT.
 * Quem grava a linha é o teste; o consumer Kafka é o DE-5.
 */
@Service
class OrderUpdatePool(
    private val queue: OrderUpdateQueue,
    private val applyResult: ApplyProcessingResult,
    private val transactions: TransactionOperations,
) {
    fun drain() {
        val executor = Executors.newVirtualThreadPerTaskExecutor()
        executor.use { pool ->
            val tasks = (1..WORKERS).map { pool.submit { consumeUntilEmpty() } }
            tasks.forEach { it.get(DRAIN_DEADLINE_SECONDS, TimeUnit.SECONDS) }
        }
    }

    internal fun consumeUntilEmpty() {
        while (true) {
            val claimed = transactions.execute<ClaimedUpdate?> { queue.claim() } ?: return
            applyClaimed(claimed)
        }
    }

    internal fun applyClaimed(claimed: ClaimedUpdate) {
        val outcome = runCatching { applyResult.apply(claimed.command) }
        val error = outcome.exceptionOrNull()
        if (error == null) {
            val attempts = outcome.getOrThrow()
            transactions.executeWithoutResult { queue.close(claimed.command.resultId, attempts) }
        } else if (error is RuntimeException) {
            transactions.executeWithoutResult { park(claimed, error) }
        } else {
            throw error
        }
    }

    private fun park(claimed: ClaimedUpdate, error: RuntimeException) {
        if (isTransient(error) && claimed.applyAttempts < ATTEMPT_LIMIT) {
            queue.release(claimed.command.resultId)
        } else {
            queue.fail(claimed.command.resultId, detail(error))
        }
    }

    private fun isTransient(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is VersionConflictLimitReached || current is TransientDataAccessException) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun detail(error: RuntimeException): String {
        val text = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
        return text.take(DETAIL_LIMIT)
    }

    private companion object {
        const val WORKERS = 2
        const val ATTEMPT_LIMIT = 3
        const val DRAIN_DEADLINE_SECONDS = 10L
        const val DETAIL_LIMIT = 500
    }
}
