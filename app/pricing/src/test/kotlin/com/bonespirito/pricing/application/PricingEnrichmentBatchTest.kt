package com.bonespirito.pricing.application

import com.bonespirito.pricing.domain.Currency
import com.bonespirito.pricing.domain.Sku
import com.bonespirito.pricing.domain.UnitPrice
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/** SKU sem preço no meio da lista e SKU repetido. A ordem publicar/reportar continua. */
class PricingEnrichmentBatchTest {
    private val orderId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val whenDone = Instant.parse("2026-12-15T12:00:00Z")
    private val events = mutableListOf<String>()
    private val published = mutableListOf<PublishedResult>()

    @Test
    fun `um sku sem preco entre varios publica so FAILURE sem payload`() {
        val stock = mapOf(
            "FUR-1" to price("12.50"),
            "SERRA" to price("3.00"),
        )
        worker(listOf("FUR-1", "AUSENTE", "SERRA"), stock).pollOnce()
        val failure = published.single() as PublishedResult.Failure
        assertThat(failure.failureReason).isEqualTo(PricingEnrichmentWorker.PRICE_NOT_FOUND)
        assertThat(events).containsExactly(
            "publish:FAILURE:PRICE_NOT_FOUND",
            "report:FAILED_WITH_TERMINAL_ERROR",
        )
    }

    @Test
    fun `cada sku distinto sai com o preco em texto e a moeda`() {
        val stock = mapOf(
            "FUR-1" to price("12.50"),
            "SERRA" to price("3.00"),
        )
        worker(listOf("FUR-1", "SERRA"), stock).pollOnce()
        val success = published.single() as PublishedResult.Success
        assertThat(success.lines.map { it.sku to it.unitPrice }).containsExactly(
            "FUR-1" to "12.50",
            "SERRA" to "3.00",
        )
        assertThat(success.lines.map { it.currency }).containsOnly("BRL")
        assertThat(events).containsExactly(
            "publish:SUCCESS:FUR-1:12.50:BRL,SERRA:3.00:BRL",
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
        val stock = mapOf("FUR-1" to price("12.50"))
        worker(listOf("FUR-1", "FUR-1"), stock).pollOnce()
        val success = published.single() as PublishedResult.Success
        assertThat(success.lines.map { it.sku }).containsExactly("FUR-1")
        assertThat(success.lines.single().unitPrice).isEqualTo("12.50")
        assertThat(events).containsExactly("publish:SUCCESS:FUR-1:12.50:BRL", "report:COMPLETED")
    }

    private fun worker(skus: List<String>, stock: Map<String, UnitPrice>): PricingEnrichmentWorker =
        PricingEnrichmentWorker(
            conductor = object : ConductorTasks {
                private var pending: PricingTask? = PricingTask(
                    taskId = "task-9",
                    workflowInstanceId = "wf-1",
                    workflowTaskId = "task-9",
                    attempt = 1,
                    orderId = orderId,
                    skus = skus.map(::Sku),
                )
                override fun poll(): PricingTask? = pending.also { pending = null }
                override fun report(task: PricingTask, status: TaskReport) {
                    events += "report:$status"
                }
            },
            catalog = PriceCatalog { sku -> stock[sku.value] },
            publisher = ResultPublisher { result ->
                published += result
                events += when (result) {
                    is PublishedResult.Success ->
                        "publish:SUCCESS:" + result.lines.joinToString(",") {
                            "${it.sku}:${it.unitPrice}:${it.currency}"
                        }
                    is PublishedResult.Failure -> "publish:FAILURE:${result.failureReason}"
                }
            },
            clock = { whenDone },
        )

    private fun price(amount: String) = UnitPrice(BigDecimal(amount), Currency("BRL"))
}
