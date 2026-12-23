package com.bonespirito.products.application

import com.bonespirito.products.domain.PhysicalAttributes
import com.bonespirito.products.domain.Product
import com.bonespirito.products.domain.ProductStatus
import com.bonespirito.products.domain.Sku
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

class ProductEnrichmentWorkerTest {
    private val orderId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val whenDone = Instant.parse("2026-12-15T12:00:00Z")
    private val events = mutableListOf<String>()

    @Test
    fun `publica o sucesso antes de reportar e a troca dessa ordem quebra o teste`() {
        val worker = worker(task(listOf("FUR-1")), mapOf("FUR-1" to product("FUR-1")))
        assertThat(worker.pollOnce()).isTrue()
        assertThat(events).containsExactly("publish:SUCCESS:FUR-1:ACTIVE", "report:COMPLETED")
    }

    @Test
    fun `cadastro ausente publica FAILURE e fecha sem retry`() {
        val worker = worker(task(listOf("NADA")), emptyMap())
        worker.pollOnce()
        assertThat(events).containsExactly(
            "publish:FAILURE:PRODUCT_NOT_FOUND",
            "report:FAILED_WITH_TERMINAL_ERROR",
        )
    }

    @Test
    fun `falha ao publicar nao completa e pede retry`() {
        val worker = worker(task(listOf("FUR-1")), mapOf("FUR-1" to product("FUR-1")), failPublish = true)
        worker.pollOnce()
        assertThat(events).containsExactly("publish:SUCCESS:FUR-1:ACTIVE", "report:FAILED")
    }

    @Test
    fun `banco fora do ar nao publica`() {
        val worker = ProductEnrichmentWorker(
            conductor = conductor(task(listOf("FUR-1"))),
            catalog = ProductCatalog { throw TechnicalFailure(IllegalStateException("banco fora")) },
            publisher = ResultPublisher { events += "publish" },
            clock = { whenDone },
        )
        worker.pollOnce()
        assertThat(events).containsExactly("report:FAILED")
    }

    @Test
    fun `excecao crua do banco reporta FAILED e nao publica`() {
        val worker = ProductEnrichmentWorker(
            conductor = conductor(task(listOf("FUR-1"))),
            catalog = ProductCatalog { throw IllegalStateException("jdbc") },
            publisher = ResultPublisher { events += "publish" },
            clock = { whenDone },
        )
        worker.pollOnce()
        assertThat(events).containsExactly("report:FAILED")
    }

    @Test
    fun `registro ou kafka fora reporta FAILED e nao publica`() {
        val worker = ProductEnrichmentWorker(
            conductor = conductor(task(listOf("FUR-1"))),
            catalog = ProductCatalog { product("FUR-1") },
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
        val worker = ProductEnrichmentWorker(
            conductor = conductor(task),
            catalog = ProductCatalog { product("FUR-1") },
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
        task: ProductTask?,
        stock: Map<String, Product>,
        failPublish: Boolean = false,
    ): ProductEnrichmentWorker = ProductEnrichmentWorker(
        conductor = conductor(task),
        catalog = ProductCatalog { sku -> stock[sku.value] },
        publisher = ResultPublisher { result ->
            events += when (result) {
                is PublishedResult.Success ->
                    "publish:SUCCESS:" + result.lines.joinToString(",") { "${it.sku}:${it.status}" }
                is PublishedResult.Failure -> "publish:FAILURE:${result.failureReason}"
            }
            if (failPublish) {
                throw TechnicalFailure(IllegalStateException("kafka fora"))
            }
        },
        clock = { whenDone },
    )

    private fun conductor(task: ProductTask?): ConductorTasks = object : ConductorTasks {
        private var pending = task
        override fun poll(): ProductTask? = pending.also { pending = null }
        override fun report(task: ProductTask, status: TaskReport) {
            events += "report:$status"
        }
    }

    private fun task(skus: List<String>, attempt: Int = 1) = ProductTask(
        taskId = "task-9",
        workflowInstanceId = "wf-1",
        workflowTaskId = "task-9",
        attempt = attempt,
        orderId = orderId,
        skus = skus.map(::Sku),
    )

    private fun product(sku: String, status: ProductStatus = ProductStatus.ACTIVE): Product {
        val created = Product.create(
            Sku(sku),
            "Furadeira",
            "descricao",
            "Ferramentas",
            PhysicalAttributes(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE),
        )
        return if (status == ProductStatus.INACTIVE) created.deactivate() else created
    }
}
