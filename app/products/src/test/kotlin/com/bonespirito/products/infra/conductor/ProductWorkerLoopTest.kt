package com.bonespirito.products.infra.conductor

import com.bonespirito.products.application.ConductorTasks
import com.bonespirito.products.application.ProductCatalog
import com.bonespirito.products.application.ProductEnrichmentWorker
import com.bonespirito.products.application.ProductTask
import com.bonespirito.products.application.ResultPublisher
import com.bonespirito.products.application.TaskReport
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

class ProductWorkerLoopTest {
    @Test
    fun `o laco faz poll e para`() {
        val polls = AtomicInteger()
        val worker = ProductEnrichmentWorker(
            conductor = object : ConductorTasks {
                override fun poll(): ProductTask? {
                    polls.incrementAndGet()
                    return null
                }
                override fun report(task: ProductTask, status: TaskReport) = Unit
            },
            catalog = ProductCatalog { null },
            publisher = ResultPublisher { },
        )
        val loop = ProductWorkerLoop(worker, idleNanos = 1_000_000)
        loop.start()
        loop.start()
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (polls.get() < 1 && System.nanoTime() < deadline) {
            LockSupport.parkNanos(1_000_000)
        }
        loop.stop()
        assertThat(polls.get()).isGreaterThanOrEqualTo(1)
        assertThat(loop.isRunning).isFalse()
    }

    @Test
    fun `com o Conductor fora o laco continua e faz poll quando ele volta`() {
        val polls = AtomicInteger()
        val worker = ProductEnrichmentWorker(
            conductor = object : ConductorTasks {
                override fun poll(): ProductTask? {
                    val n = polls.incrementAndGet()
                    if (n < 3) {
                        error("conductor fora")
                    }
                    return null
                }

                override fun report(task: ProductTask, status: TaskReport) = Unit
            },
            catalog = ProductCatalog { null },
            publisher = ResultPublisher { },
        )
        val loop = ProductWorkerLoop(worker, idleNanos = 1_000_000)
        loop.start()
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (polls.get() < 3 && System.nanoTime() < deadline) {
            LockSupport.parkNanos(1_000_000)
        }
        loop.stop()
        assertThat(polls.get()).isGreaterThanOrEqualTo(3)
        assertThat(loop.isRunning).isFalse()
    }

    @Test
    fun `o poll ocioso espera pelo menos um segundo`() {
        val parks = ConcurrentLinkedQueue<Long>()
        val loop = ProductWorkerLoop(
            worker = idleWorker { null },
            park = { nanos -> parks.add(nanos) },
        )
        loop.start()
        await { parks.isNotEmpty() }
        loop.stop()
        assertThat(parks.peek()).isGreaterThanOrEqualTo(1_000_000_000L)
    }

    @Test
    fun `falha seguida recua ate o teto e o poll que volta zera`() {
        val idle = 1_000_000_000L
        val cap = 4_000_000_000L
        val polls = AtomicInteger()
        val parks = ConcurrentLinkedQueue<Long>()
        val loop = ProductWorkerLoop(
            worker = idleWorker {
                when (polls.incrementAndGet()) {
                    5 -> null
                    else -> error("conductor fora")
                }
            },
            idleNanos = idle,
            maxBackoffNanos = cap,
            park = { nanos -> parks.add(nanos) },
        )
        loop.start()
        await { parks.size >= 6 }
        loop.stop()
        assertThat(parks.toList().take(6)).containsExactly(idle, idle * 2, cap, cap, idle, idle)
    }

    @Test
    fun `o teto padrao do recuo e trinta segundos`() {
        val parks = ConcurrentLinkedQueue<Long>()
        val loop = ProductWorkerLoop(
            worker = idleWorker { error("conductor fora") },
            park = { nanos -> parks.add(nanos) },
        )
        loop.start()
        await { parks.size >= 6 }
        loop.stop()
        assertThat(parks.peek()).isEqualTo(1_000_000_000L)
        assertThat(parks.toList()[5]).isEqualTo(30_000_000_000L)
    }

    private fun idleWorker(poll: () -> ProductTask?): ProductEnrichmentWorker =
        ProductEnrichmentWorker(
            conductor = object : ConductorTasks {
                override fun poll(): ProductTask? = poll()
                override fun report(task: ProductTask, status: TaskReport) = Unit
            },
            catalog = ProductCatalog { null },
            publisher = ResultPublisher { },
        )

    private fun await(done: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (!done() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(1_000_000)
        }
    }
}
