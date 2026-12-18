package com.bonespirito.customers.infra.conductor

import com.bonespirito.customers.application.ConductorTasks
import com.bonespirito.customers.application.CustomerCatalog
import com.bonespirito.customers.application.CustomerEnrichmentWorker
import com.bonespirito.customers.application.CustomerTask
import com.bonespirito.customers.application.ResultPublisher
import com.bonespirito.customers.application.TaskReport
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

class CustomerWorkerLoopTest {
    @Test
    fun `o laco faz poll e para`() {
        val polls = AtomicInteger()
        val worker = CustomerEnrichmentWorker(
            conductor = object : ConductorTasks {
                override fun poll(): CustomerTask? {
                    polls.incrementAndGet()
                    return null
                }
                override fun report(task: CustomerTask, status: TaskReport) = Unit
            },
            catalog = CustomerCatalog { null },
            publisher = ResultPublisher { },
        )
        val loop = CustomerWorkerLoop(worker, idleNanos = 1_000_000)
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
        val worker = CustomerEnrichmentWorker(
            conductor = object : ConductorTasks {
                override fun poll(): CustomerTask? {
                    val n = polls.incrementAndGet()
                    if (n < 3) {
                        error("conductor fora")
                    }
                    return null
                }

                override fun report(task: CustomerTask, status: TaskReport) = Unit
            },
            catalog = CustomerCatalog { null },
            publisher = ResultPublisher { },
        )
        val loop = CustomerWorkerLoop(worker, idleNanos = 1_000_000)
        loop.start()
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (polls.get() < 3 && System.nanoTime() < deadline) {
            LockSupport.parkNanos(1_000_000)
        }
        loop.stop()
        assertThat(polls.get()).isGreaterThanOrEqualTo(3)
        assertThat(loop.isRunning).isFalse()
    }
}
