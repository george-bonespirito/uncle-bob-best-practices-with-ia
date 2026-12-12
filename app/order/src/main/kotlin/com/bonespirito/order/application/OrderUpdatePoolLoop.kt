package com.bonespirito.order.application

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.SmartLifecycle
import org.springframework.stereotype.Component
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

/**
 * Liga o pool no processo. Sem isso, a linha que o consumer grava
 * fica PENDING até alguém chamar [OrderUpdatePool.drain].
 */
@Component
@ConditionalOnProperty(prefix = "order.update-pool", name = ["enabled"], havingValue = "true")
class OrderUpdatePoolLoop(
    private val pool: OrderUpdatePool,
) : SmartLifecycle {

    private val running = AtomicBoolean(false)
    private var worker: Thread? = null

    override fun start() {
        if (!running.compareAndSet(false, true)) {
            return
        }
        worker = Thread.ofVirtual().name("order-update-pool").start(this::drain)
    }

    override fun stop() {
        running.set(false)
        worker?.let { LockSupport.unpark(it) }
        worker?.join(STOP_WAIT_MS)
    }

    override fun isRunning(): Boolean = running.get()

    private fun drain() {
        while (running.get()) {
            runCatching { pool.consumeUntilEmpty() }
                .onFailure { log.warn("falha no pool: {}", it.javaClass.simpleName) }
            if (running.get()) {
                LockSupport.parkNanos(IDLE_NS)
            }
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(OrderUpdatePoolLoop::class.java)
        const val IDLE_NS = 20_000_000L
        const val STOP_WAIT_MS = 5_000L
    }
}
