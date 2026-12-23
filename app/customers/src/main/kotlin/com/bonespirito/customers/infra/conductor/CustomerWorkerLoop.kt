package com.bonespirito.customers.infra.conductor

import com.bonespirito.customers.application.CustomerEnrichmentWorker
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

/**
 * Laço em virtual thread. Só existe quando `customers.worker.enabled=true`.
 * Sem tarefa, espera pelo menos 1s. Se o poll falha, a espera dobra até um teto.
 */
class CustomerWorkerLoop(
    private val worker: CustomerEnrichmentWorker,
    private val idleNanos: Long = IDLE_NS,
    private val maxBackoffNanos: Long = MAX_BACKOFF_NS,
    private val park: (Long) -> Unit = { nanos -> LockSupport.parkNanos(nanos) },
    private val stopWaitMs: Long = STOP_WAIT_MS,
) : SmartLifecycle {
    private val running = AtomicBoolean(false)
    private var thread: Thread? = null

    override fun start() {
        if (!running.compareAndSet(false, true)) {
            return
        }
        thread = Thread.ofVirtual().name("customers-worker").start(this::drain)
    }

    override fun stop() {
        running.set(false)
        thread?.let { LockSupport.unpark(it) }
        thread?.join(stopWaitMs)
    }

    override fun isRunning(): Boolean = running.get()

    private fun drain() {
        var failures = 0
        while (running.get()) {
            val outcome = runCatching { worker.pollOnce() }
            outcome.onFailure { log.warn("falha no worker de customers: {}", it.javaClass.simpleName) }
            if (!running.get()) {
                return
            }
            if (outcome.getOrNull() == true) {
                failures = 0
                continue
            }
            if (outcome.isFailure) {
                failures += 1
                park(backoffNanos(failures))
            } else {
                failures = 0
                park(idleNanos)
            }
        }
    }

    private fun backoffNanos(failures: Int): Long {
        val steps = (failures - 1).coerceIn(0, MAX_SHIFT)
        var delay = idleNanos
        repeat(steps) {
            if (delay > maxBackoffNanos / 2) {
                return maxBackoffNanos
            }
            delay *= 2
        }
        return minOf(delay, maxBackoffNanos)
    }

    internal companion object {
        val log = LoggerFactory.getLogger(CustomerWorkerLoop::class.java)
        const val IDLE_NS = 1_000_000_000L
        const val MAX_BACKOFF_NS = 30_000_000_000L
        const val MAX_SHIFT = 16

        /** T_max. O grace do cluster é 60 s e o close do producer leva até 10 s. */
        const val STOP_WAIT_MS = 40_000L
    }
}
