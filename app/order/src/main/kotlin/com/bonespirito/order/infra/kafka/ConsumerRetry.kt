package com.bonespirito.order.infra.kafka

import org.springframework.dao.TransientDataAccessException

/**
 * Três tentativas, com 200 ms, 500 ms e 1 s, e depois desiste
 * (ADR order/0007). O que não está na lista curta não espera.
 */
class ConsumerRetry(
    private val wait: (Long) -> Unit = { Thread.sleep(it) },
) {
    fun <T> run(action: () -> T): RetryOutcome<T> {
        var outcome: RetryOutcome<T>? = null
        var attempt = 1
        while (outcome == null) {
            val result = runCatching(action)
            val failure = result.exceptionOrNull()
            val retry = result.isFailure && failure != null && isTransient(failure)
            if (retry) {
                wait(DELAYS[attempt - 1])
            }
            outcome = when {
                result.isSuccess -> RetryOutcome.Done(result.getOrThrow(), attempt)
                !retry || attempt == ATTEMPTS ->
                    RetryOutcome.GiveUp(failure ?: IllegalStateException("tentativa"), attempt)
                else -> null
            }
            if (outcome == null) {
                attempt += 1
            }
        }
        return outcome
    }

    companion object {
        const val ATTEMPTS = 3
        val DELAYS = longArrayOf(200L, 500L, 1_000L)

        fun isTransient(error: Throwable): Boolean {
            var current: Throwable? = error
            while (current != null) {
                if (current is TransientDataAccessException || current is SchemaLookupTimeoutException) {
                    return true
                }
                current = current.cause
            }
            return false
        }
    }
}

sealed interface RetryOutcome<out T> {
    data class Done<T>(val value: T, val attempt: Int) : RetryOutcome<T>
    data class GiveUp(val error: Throwable, val attempt: Int) : RetryOutcome<Nothing>
}
