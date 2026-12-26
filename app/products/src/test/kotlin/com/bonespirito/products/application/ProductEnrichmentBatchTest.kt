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

/** SKU ausente no meio da lista, INACTIVE e SKU repetido. A ordem publicar/reportar continua. */
class ProductEnrichmentBatchTest {
    private val orderId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val whenDone = Instant.parse("2026-12-15T12:00:00Z")
    private val events = mutableListOf<String>()
    private val published = mutableListOf<PublishedResult>()

    @Test
    fun `um sku ausente entre varios publica so FAILURE sem payload`() {
        val stock = mapOf(
            "FUR-1" to product("FUR-1", ProductStatus.ACTIVE),
            "SERRA" to product("SERRA", ProductStatus.INACTIVE),
        )
        worker(listOf("FUR-1", "AUSENTE", "SERRA"), stock).pollOnce()
        val failure = published.single() as PublishedResult.Failure
        assertThat(failure.failureReason).isEqualTo(ProductEnrichmentWorker.PRODUCT_NOT_FOUND)
        assertThat(events).containsExactly(
            "publish:FAILURE:PRODUCT_NOT_FOUND",
            "report:FAILED_WITH_TERMINAL_ERROR",
        )
    }

    @Test
    fun `sku inativo sai em SUCCESS com status INACTIVE`() {
        val stock = mapOf(
            "FUR-1" to product("FUR-1", ProductStatus.ACTIVE, "Furadeira"),
            "SERRA" to product("SERRA", ProductStatus.INACTIVE, "Serra"),
        )
        worker(listOf("FUR-1", "SERRA"), stock).pollOnce()
        val success = published.single() as PublishedResult.Success
        assertThat(success.lines.map { it.sku to it.status }).containsExactly(
            "FUR-1" to "ACTIVE",
            "SERRA" to "INACTIVE",
        )
        assertThat(success.lines.map { it.name }).containsExactly("Furadeira", "Serra")
        assertThat(success.lines.map { it.category }).containsOnly("Ferramentas")
        assertThat(events).containsExactly(
            "publish:SUCCESS:FUR-1:ACTIVE,SERRA:INACTIVE",
            "report:COMPLETED",
        )
    }

    @Test
    fun `lista de skus vazia publica SUCCESS sem linhas e completa`() {
        worker(emptyList(), emptyMap()).pollOnce()
        val success = published.single() as PublishedResult.Success
        assertThat(success.lines).isEmpty()
        assertThat(events).containsExactly("publish:SUCCESS:", "report:COMPLETED")
    }

    @Test
    fun `sku repetido sai uma linha so`() {
        val stock = mapOf("FUR-1" to product("FUR-1", ProductStatus.ACTIVE))
        worker(listOf("FUR-1", "FUR-1"), stock).pollOnce()
        val success = published.single() as PublishedResult.Success
        assertThat(success.lines.map { it.sku }).containsExactly("FUR-1")
        assertThat(events.first()).isEqualTo("publish:SUCCESS:FUR-1:ACTIVE")
        assertThat(events).containsExactly("publish:SUCCESS:FUR-1:ACTIVE", "report:COMPLETED")
    }

    private fun worker(skus: List<String>, stock: Map<String, Product>): ProductEnrichmentWorker =
        ProductEnrichmentWorker(
            conductor = object : ConductorTasks {
                private var pending: ProductTask? = ProductTask(
                    taskId = "task-9",
                    workflowInstanceId = "wf-1",
                    workflowTaskId = "task-9",
                    attempt = 1,
                    orderId = orderId,
                    skus = skus.map(::Sku),
                )
                override fun poll(): ProductTask? = pending.also { pending = null }
                override fun report(task: ProductTask, status: TaskReport) {
                    events += "report:$status"
                }
            },
            catalog = ProductCatalog { sku -> stock[sku.value] },
            publisher = ResultPublisher { result ->
                published += result
                events += when (result) {
                    is PublishedResult.Success ->
                        "publish:SUCCESS:" + result.lines.joinToString(",") { "${it.sku}:${it.status}" }
                    is PublishedResult.Failure -> "publish:FAILURE:${result.failureReason}"
                }
            },
            clock = { whenDone },
        )

    private fun product(sku: String, status: ProductStatus, name: String = sku): Product {
        val created = Product.create(
            Sku(sku),
            name,
            "descricao",
            "Ferramentas",
            PhysicalAttributes(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE),
        )
        return if (status == ProductStatus.INACTIVE) created.deactivate() else created
    }
}
