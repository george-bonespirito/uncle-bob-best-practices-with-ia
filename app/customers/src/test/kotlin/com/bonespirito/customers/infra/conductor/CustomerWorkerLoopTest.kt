package com.bonespirito.customers.infra.conductor

import com.bonespirito.customers.application.ConductorTasks
import com.bonespirito.customers.application.CustomerCatalog
import com.bonespirito.customers.application.CustomerEnrichmentWorker
import com.bonespirito.customers.application.CustomerTask
import com.bonespirito.customers.application.ResultPublisher
import com.bonespirito.customers.application.TaskReport
import com.bonespirito.customers.domain.Customer
import com.bonespirito.customers.domain.DeliveryAddress
import com.bonespirito.customers.domain.Document
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

    @Test
    fun `o poll ocioso espera pelo menos um segundo`() {
        val parks = ConcurrentLinkedQueue<Long>()
        val loop = CustomerWorkerLoop(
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
        val loop = CustomerWorkerLoop(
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
    fun `a task em curso publica e reporta e o poll seguinte nao começa`() {
        assertThat(CustomerWorkerLoop.STOP_WAIT_MS).isEqualTo(40_000L)
        val polls = AtomicInteger()
        val events = ConcurrentLinkedQueue<String>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val task = CustomerTask(
            taskId = "task-9",
            workflowInstanceId = "wf-1",
            workflowTaskId = "task-9",
            attempt = 1,
            orderId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
            customerId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
        )
        val worker = CustomerEnrichmentWorker(
            conductor = object : ConductorTasks {
                private var pending: CustomerTask? = task
                override fun poll(): CustomerTask? {
                    polls.incrementAndGet()
                    return pending.also { pending = null }
                }
                override fun report(task: CustomerTask, status: TaskReport) {
                    events += "report:$status"
                }
            },
            catalog = CustomerCatalog {
                Customer.create(
                    "Ada Lovelace",
                    Document.of("52998224725"),
                    DeliveryAddress(UUID.fromString("33333333-3333-3333-3333-333333333333")),
                )
            },
            publisher = ResultPublisher {
                events += "publish"
                entered.countDown()
                check(release.await(HANG.toMillis(), TimeUnit.MILLISECONDS)) { "publicacao nao foi liberada" }
            },
            clock = { Instant.parse("2026-12-15T12:00:00Z") },
        )
        val loop = CustomerWorkerLoop(worker, idleNanos = 1_000_000, stopWaitMs = HANG.toMillis())
        loop.start()
        assertThat(entered.await(HANG.toMillis(), TimeUnit.MILLISECONDS)).isTrue()
        val stopper = Thread { loop.stop() }
        stopper.start()
        assertThat(await(HANG) { !loop.isRunning }).isTrue()
        assertThat(stopper.isAlive).isTrue()
        assertThat(polls.get()).isEqualTo(1)
        assertThat(events).containsExactly("publish")
        release.countDown()
        stopper.join(HANG.toMillis())
        assertThat(stopper.isAlive).isFalse()
        assertThat(events).containsExactly("publish", "report:COMPLETED")
        assertThat(polls.get()).isEqualTo(1)
        events += "close"
        assertThat(events).containsExactly("publish", "report:COMPLETED", "close")
    }

    private fun idleWorker(poll: () -> CustomerTask?): CustomerEnrichmentWorker =
        CustomerEnrichmentWorker(
            conductor = object : ConductorTasks {
                override fun poll(): CustomerTask? = poll()
                override fun report(task: CustomerTask, status: TaskReport) = Unit
            },
            catalog = CustomerCatalog { null },
            publisher = ResultPublisher { },
        )

    private fun await(timeout: Duration = Duration.ofSeconds(5), done: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + timeout.toNanos()
        while (!done() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(1_000_000)
        }
        return done()
    }

    private companion object {
        val HANG: Duration = Duration.ofSeconds(30)
    }
}
