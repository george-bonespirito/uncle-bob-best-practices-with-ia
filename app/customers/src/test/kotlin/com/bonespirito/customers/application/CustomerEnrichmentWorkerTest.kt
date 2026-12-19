package com.bonespirito.customers.application

import com.bonespirito.customers.domain.Customer
import com.bonespirito.customers.domain.DeliveryAddress
import com.bonespirito.customers.domain.Document
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class CustomerEnrichmentWorkerTest {
    private val orderId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val customerId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val addressId = UUID.fromString("33333333-3333-3333-3333-333333333333")
    private val whenDone = Instant.parse("2026-12-15T12:00:00Z")
    private val events = mutableListOf<String>()

    @Test
    fun `publica o sucesso antes de completar`() {
        val task = task()
        val worker = worker(task, customer(), failPublish = false)
        assertThat(worker.pollOnce()).isTrue()
        assertThat(events).containsExactly("publish:SUCCESS:Ada Lovelace", "report:COMPLETED")
    }

    @Test
    fun `cadastro ausente publica FAILURE e fecha sem retry`() {
        val task = task()
        val worker = worker(task, customer = null, failPublish = false)
        worker.pollOnce()
        assertThat(events).containsExactly(
            "publish:FAILURE:CUSTOMER_NOT_FOUND",
            "report:FAILED_WITH_TERMINAL_ERROR",
        )
    }

    @Test
    fun `falha ao publicar nao completa e pede retry`() {
        val worker = worker(task(), customer(), failPublish = true)
        worker.pollOnce()
        assertThat(events).containsExactly("publish:SUCCESS:Ada Lovelace", "report:FAILED")
    }

    @Test
    fun `banco fora do ar nao publica`() {
        val conductor = conductor(task())
        val worker = CustomerEnrichmentWorker(
            conductor = conductor,
            catalog = CustomerCatalog { throw TechnicalFailure(IllegalStateException("banco fora")) },
            publisher = ResultPublisher { events += "publish" },
            clock = { whenDone },
        )
        worker.pollOnce()
        assertThat(events).containsExactly("report:FAILED")
    }

    @Test
    fun `excecao crua do banco reporta FAILED e nao publica`() {
        val worker = CustomerEnrichmentWorker(
            conductor = conductor(task()),
            catalog = CustomerCatalog { throw IllegalStateException("jdbc") },
            publisher = ResultPublisher { events += "publish" },
            clock = { whenDone },
        )
        worker.pollOnce()
        assertThat(events).containsExactly("report:FAILED")
    }

    @Test
    fun `excecao crua ao publicar reporta FAILED`() {
        val worker = CustomerEnrichmentWorker(
            conductor = conductor(task()),
            catalog = CustomerCatalog { customer() },
            publisher = ResultPublisher { throw IllegalStateException("registro") },
            clock = { whenDone },
        )
        worker.pollOnce()
        assertThat(events).containsExactly("report:FAILED")
    }

    @Test
    fun `poll vazio nao publica nem reporta`() {
        val worker = worker(task = null, customer = null, failPublish = false)
        assertThat(worker.pollOnce()).isFalse()
        assertThat(events).isEmpty()
    }

    @Test
    fun `o resultId da mensagem e o da tentativa`() {
        val task = task(attempt = 2)
        val published = mutableListOf<PublishedResult>()
        val worker = CustomerEnrichmentWorker(
            conductor = conductor(task),
            catalog = CustomerCatalog { customer() },
            publisher = ResultPublisher { published += it },
            clock = { whenDone },
        )
        worker.process(task)
        val key = published.single().key
        assertThat(key.resultId).isEqualTo(ResultIds().of(task.workflowTaskId, 2))
        assertThat(key.occurredAt).isEqualTo(whenDone)
        assertThat(key.orderId).isEqualTo(orderId)
    }

    private fun worker(task: CustomerTask?, customer: Customer?, failPublish: Boolean): CustomerEnrichmentWorker =
        CustomerEnrichmentWorker(
            conductor = conductor(task),
            catalog = CustomerCatalog { customer },
            publisher = ResultPublisher { result ->
                val label = when (result) {
                    is PublishedResult.Success -> "publish:SUCCESS:${result.legalName}"
                    is PublishedResult.Failure -> "publish:FAILURE:${result.failureReason}"
                }
                events += label
                if (failPublish) {
                    throw TechnicalFailure(IllegalStateException("kafka fora"))
                }
            },
            clock = { whenDone },
        )

    private fun conductor(task: CustomerTask?): ConductorTasks = object : ConductorTasks {
        private var pending = task
        override fun poll(): CustomerTask? = pending.also { pending = null }
        override fun report(task: CustomerTask, status: TaskReport) {
            events += "report:$status"
        }
    }

    private fun task(attempt: Int = 1) = CustomerTask(
        taskId = "task-9",
        workflowInstanceId = "wf-1",
        workflowTaskId = "task-9",
        attempt = attempt,
        orderId = orderId,
        customerId = customerId,
    )

    private fun customer(): Customer = Customer.create(
        "Ada Lovelace",
        Document.of("52998224725"),
        DeliveryAddress(addressId),
    )
}
