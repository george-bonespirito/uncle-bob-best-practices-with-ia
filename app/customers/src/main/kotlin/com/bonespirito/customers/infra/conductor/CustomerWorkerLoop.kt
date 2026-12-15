package com.bonespirito.customers.infra.conductor

import com.bonespirito.customers.application.CustomerEnrichmentWorker
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

/** Laço em virtual thread. Só existe quando `customers.worker.enabled=true`. */
class CustomerWorkerLoop(
    private val worker: CustomerEnrichmentWorker,
    private val idleNanos: Long = IDLE_NS,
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
        thread?.join(STOP_WAIT_MS)
    }

    override fun isRunning(): Boolean = running.get()

    private fun drain() {
        while (running.get()) {
            val worked = runCatching { worker.pollOnce() }
                .onFailure { log.warn("falha no worker de customers: {}", it.javaClass.simpleName) }
                .getOrDefault(false)
            if (running.get() && !worked) {
                LockSupport.parkNanos(idleNanos)
            }
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(CustomerWorkerLoop::class.java)
        const val IDLE_NS = 20_000_000L
        const val STOP_WAIT_MS = 5_000L
    }
}
