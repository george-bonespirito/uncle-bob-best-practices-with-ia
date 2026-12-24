package com.bonespirito.pricing.application

import com.bonespirito.pricing.domain.Currency
import com.bonespirito.pricing.domain.Sku
import com.bonespirito.pricing.domain.UnitPrice
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

class PricingEnrichmentWorkerTest {
    private val orderId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val whenDone = Instant.parse("2026-12-15T12:00:00Z")
    private val events = mutableListOf<String>()

    @Test
    fun `publica o sucesso antes de reportar e a troca dessa ordem quebra o teste`() {
        val worker = worker(task(listOf("FUR-1")), mapOf("FUR-1" to price("12.50")))
        assertThat(worker.pollOnce()).isTrue()
        assertThat(events).containsExactly("publish:SUCCESS:FUR-1:12.50:BRL", "report:COMPLETED")
    }

    @Test
    fun `preco zero publica SUCCESS e nao e ausencia`() {
        val worker = worker(task(listOf("FUR-0")), mapOf("FUR-0" to price("0.00")))
        worker.pollOnce()
        assertThat(events).containsExactly("publish:SUCCESS:FUR-0:0.00:BRL", "report:COMPLETED")
    }

    @Test
    fun `cadastro ausente publica FAILURE e fecha sem retry`() {
        val worker = worker(task(listOf("NADA")), emptyMap())
        worker.pollOnce()
        assertThat(events).containsExactly(
            "publish:FAILURE:PRICE_NOT_FOUND",
            "report:FAILED_WITH_TERMINAL_ERROR",
        )
    }

    @Test
    fun `falha ao publicar nao completa e pede retry`() {
        val worker = worker(task(listOf("FUR-1")), mapOf("FUR-1" to price("12.50")), failPublish = true)
        worker.pollOnce()
        assertThat(events).containsExactly("publish:SUCCESS:FUR-1:12.50:BRL", "report:FAILED")
    }

    @Test
    fun `banco fora do ar nao publica`() {
        val worker = PricingEnrichmentWorker(
            conductor = conductor(task(listOf("FUR-1"))),
            catalog = PriceCatalog { throw TechnicalFailure(IllegalStateException("banco fora")) },
            publisher = ResultPublisher { events += "publish" },
            clock = { whenDone },
        )
        worker.pollOnce()
        assertThat(events).containsExactly("report:FAILED")
    }

    @Test
    fun `excecao crua do banco reporta FAILED e nao publica`() {
        val worker = PricingEnrichmentWorker(
            conductor = conductor(task(listOf("FUR-1"))),
            catalog = PriceCatalog { throw IllegalStateException("jdbc") },
            publisher = ResultPublisher { events += "publish" },
            clock = { whenDone },
        )
        worker.pollOnce()
        assertThat(events).containsExactly("report:FAILED")
    }

    @Test
    fun `registro ou kafka fora reporta FAILED e nao publica`() {
        val worker = PricingEnrichmentWorker(
            conductor = conductor(task(listOf("FUR-1"))),
            catalog = PriceCatalog { price("12.50") },
            publisher = ResultPublisher { throw IllegalStateException("registro") },
            clock = { whenDone },
        )
        worker.pollOnce()
        assertThat(events).containsExactly("report:FAILED")
    }

    @Test
    fun `poll vazio nao publica nem reporta`() {
        val worker = worker(task = null, stock = emptyMap())
        assertThat(worker.pollOnce()).isFalse()
        assertThat(events).isEmpty()
    }

    @Test
    fun `o resultId da mensagem e o da tentativa`() {
        val task = task(listOf("FUR-1"), attempt = 2)
        val published = mutableListOf<PublishedResult>()
        val worker = PricingEnrichmentWorker(
            conductor = conductor(task),
            catalog = PriceCatalog { price("12.50") },
            publisher = ResultPublisher { published += it },
            clock = { whenDone },
        )
        worker.process(task)
        val key = published.single().key
        assertThat(key.resultId).isEqualTo(ResultIds().of(task.workflowTaskId, 2))
        assertThat(key.occurredAt).isEqualTo(whenDone)
        assertThat(key.orderId).isEqualTo(orderId)
    }

    private fun worker(
        task: PricingTask?,
        stock: Map<String, UnitPrice>,
        failPublish: Boolean = false,
    ): PricingEnrichmentWorker = PricingEnrichmentWorker(
        conductor = conductor(task),
        catalog = PriceCatalog { sku -> stock[sku.value] },
        publisher = ResultPublisher { result ->
            events += when (result) {
                is PublishedResult.Success ->
                    "publish:SUCCESS:" + result.lines.joinToString(",") { "${it.sku}:${it.unitPrice}:${it.currency}" }
                is PublishedResult.Failure -> "publish:FAILURE:${result.failureReason}"
            }
            if (failPublish) {
                throw TechnicalFailure(IllegalStateException("kafka fora"))
            }
        },
        clock = { whenDone },
    )

    private fun conductor(task: PricingTask?): ConductorTasks = object : ConductorTasks {
        private var pending = task
        override fun poll(): PricingTask? = pending.also { pending = null }
        override fun report(task: PricingTask, status: TaskReport) {
            events += "report:$status"
        }
    }

    private fun task(skus: List<String>, attempt: Int = 1) = PricingTask(
        taskId = "task-9",
        workflowInstanceId = "wf-1",
        workflowTaskId = "task-9",
        attempt = attempt,
        orderId = orderId,
        skus = skus.map(::Sku),
    )

    private fun price(amount: String) = UnitPrice(BigDecimal(amount), Currency("BRL"))
}
