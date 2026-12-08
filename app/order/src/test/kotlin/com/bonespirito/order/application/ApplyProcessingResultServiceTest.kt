package com.bonespirito.order.application

import com.bonespirito.order.application.port.EnrichmentUnitOfWork
import com.bonespirito.order.application.port.LoadedEnrichment
import com.bonespirito.order.domain.OrderStatus.AWAITING_MASTER_DATA
import com.bonespirito.order.domain.OrderStatus.PROCESSING
import com.bonespirito.order.domain.policy.CUSTOMER_NOT_FOUND
import com.bonespirito.order.domain.policy.CustomerSnapshotData
import com.bonespirito.order.domain.policy.EnrichmentOutcome.FAILURE
import com.bonespirito.order.domain.policy.EnrichmentOutcome.SUCCESS
import com.bonespirito.order.domain.policy.EnrichmentResult
import com.bonespirito.order.domain.policy.EnrichmentTask
import com.bonespirito.order.domain.policy.EnrichmentTask.CUSTOMER
import com.bonespirito.order.domain.policy.EnrichmentTask.PRICING
import com.bonespirito.order.domain.policy.EnrichmentTask.PRODUCT
import com.bonespirito.order.domain.policy.InvalidEnrichment.CUSTOMER_SNAPSHOT_MISSING
import com.bonespirito.order.domain.policy.InvalidEnrichment.PRICE_LINE_MISSING
import com.bonespirito.order.domain.policy.InvalidEnrichment.PRODUCT_LINE_MISSING
import com.bonespirito.order.domain.policy.ItemEnrichment
import com.bonespirito.order.domain.policy.OrderEnrichment
import com.bonespirito.order.domain.policy.PriceLine
import com.bonespirito.order.domain.policy.PriceSnapshot
import com.bonespirito.order.domain.policy.ProductLine
import com.bonespirito.order.domain.policy.ProductSnapshotData
import com.bonespirito.order.domain.policy.EnrichedProductStatus.ACTIVE
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.transaction.support.SimpleTransactionStatus
import org.springframework.transaction.support.TransactionCallback
import org.springframework.transaction.support.TransactionOperations
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class ApplyProcessingResultServiceTest {

    private val orderId = UUID.fromString("00000000-0000-0000-0000-000000000029")
    private val addressId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")

    @Test
    fun `o mesmo resultId de novo nao muda o Order nem a version`() {
        val work = Memoria()
        val service = service(work)
        val command = customerSuccess(UUID.randomUUID())

        service.apply(command)
        val version = work.version
        val state = work.state
        service.apply(command)

        assertThat(work.version).isEqualTo(version)
        assertThat(work.state).isEqualTo(state)
        assertThat(work.saves).isEqualTo(1)
    }

    @Test
    fun `SUCCESS invalido falha e nao grava`() {
        val work = Memoria()
        val service = service(work)
        val semCliente = command(UUID.randomUUID(), EnrichmentResult(CUSTOMER, SUCCESS))
        val semProduto = command(
            UUID.randomUUID(),
            EnrichmentResult(
                PRODUCT,
                SUCCESS,
                products = listOf(ProductLine("SKU-1", ProductSnapshotData("Parafuso", "Ferragens"), ACTIVE)),
            ),
        )
        val semPreco = command(
            UUID.randomUUID(),
            EnrichmentResult(
                PRICING,
                SUCCESS,
                prices = listOf(PriceLine("SKU-1", PriceSnapshot(BigDecimal.ONE, "BRL"))),
            ),
        )

        assertThatThrownBy { service.apply(semCliente) }
            .isInstanceOf(InvalidProcessingResult::class.java)
            .extracting("reason")
            .isEqualTo(CUSTOMER_SNAPSHOT_MISSING)
        assertThatThrownBy { service.apply(semProduto) }
            .isInstanceOf(InvalidProcessingResult::class.java)
            .extracting("reason")
            .isEqualTo(PRODUCT_LINE_MISSING)
        assertThatThrownBy { service.apply(semPreco) }
            .isInstanceOf(InvalidProcessingResult::class.java)
            .extracting("reason")
            .isEqualTo(PRICE_LINE_MISSING)
        assertThat(work.version).isZero()
        assertThat(work.results).isEmpty()
        assertThat(work.state.customerSnapshot).isNull()
        assertThat(work.state.items).allMatch { it.product == null && it.price == null }
    }

    @Test
    fun `FAILURE depois do SUCCESS da mesma task deixa o Order como estava`() {
        val work = Memoria()
        val service = service(work)
        service.apply(customerSuccess(UUID.randomUUID()))
        val depoisDoSucesso = work.state
        val version = work.version

        service.apply(command(UUID.randomUUID(), EnrichmentResult(CUSTOMER, FAILURE, failureCode = CUSTOMER_NOT_FOUND)))

        assertThat(work.state).isEqualTo(depoisDoSucesso)
        assertThat(work.version).isEqualTo(version)
        assertThat(work.state.customerSnapshot?.legalName).isEqualTo("Ada")
        assertThat(work.state.status).isEqualTo(PROCESSING)
    }

    @Test
    fun `duas escritas da mesma version conflitam, recarregam e as duas mudancas ficam`() {
        val work = Memoria(travaNasDuasPrimeirasLeituras = true)
        val service = service(work)
        val erros = ConcurrentLinkedQueue<Throwable>()
        val cliente = Thread {
            runCatching { service.apply(customerSuccess(UUID.randomUUID())) }
                .onFailure { erros.add(it) }
        }
        val produto = Thread {
            runCatching {
                service.apply(
                    command(
                        UUID.randomUUID(),
                        EnrichmentResult(PRODUCT, FAILURE, failureCode = "PRODUCT_NOT_FOUND"),
                    ),
                )
            }.onFailure { erros.add(it) }
        }

        cliente.start()
        produto.start()
        assertThat(cliente.join(java.time.Duration.ofSeconds(10))).isTrue()
        assertThat(produto.join(java.time.Duration.ofSeconds(10))).isTrue()

        assertThat(erros).isEmpty()
        assertThat(work.state.customerSnapshot?.legalName).isEqualTo("Ada")
        assertThat(work.state.status).isEqualTo(AWAITING_MASTER_DATA)
        assertThat(work.state.tasks.getValue(CUSTOMER).successApplied).isTrue()
        assertThat(work.state.tasks.getValue(PRODUCT).missingMasterData).isTrue()
        assertThat(work.version).isEqualTo(2)
    }

    @Test
    fun `passado o teto de conflitos o caso de uso falha com erro proprio`() {
        val work = Memoria(conflitoSempre = true)
        val service = service(work)

        assertThatThrownBy { service.apply(customerSuccess(UUID.randomUUID())) }
            .isInstanceOf(VersionConflictLimitReached::class.java)
            .extracting("attempts")
            .isEqualTo(3)
        assertThat(work.loads).isEqualTo(3)
        assertThat(work.version).isZero()
        assertThat(work.results).isEmpty()
    }

    private fun service(work: Memoria) = ApplyProcessingResultService(work, TransacaoDireta())

    private fun customerSuccess(resultId: UUID) = command(
        resultId,
        EnrichmentResult(CUSTOMER, SUCCESS, customer = CustomerSnapshotData("Ada", "123", addressId)),
    )

    private fun command(resultId: UUID, enrichment: EnrichmentResult) =
        ProcessingResultCommand(resultId, orderId, enrichment)

    private class TransacaoDireta : TransactionOperations {
        override fun <T : Any?> execute(action: TransactionCallback<T>): T? =
            action.doInTransaction(SimpleTransactionStatus())
    }

    private class Memoria(
        private val travaNasDuasPrimeirasLeituras: Boolean = false,
        private val conflitoSempre: Boolean = false,
    ) : EnrichmentUnitOfWork {
        private val lock = Any()
        private val leituras = AtomicInteger(0)
        private val barreira = CountDownLatch(2)
        var version = 0L
        var loads = 0
        var saves = 0
        val results = mutableSetOf<UUID>()
        var state = OrderEnrichment(
            PROCESSING,
            items = listOf(ItemEnrichment("SKU-1"), ItemEnrichment("SKU-2")),
        )

        override fun alreadyApplied(resultId: UUID): Boolean = synchronized(lock) { resultId in results }

        override fun load(orderId: UUID): LoadedEnrichment {
            val snap = synchronized(lock) {
                loads++
                LoadedEnrichment(
                    orderId,
                    version,
                    state.copy(items = state.items.toList(), tasks = state.tasks.toMap()),
                )
            }
            if (travaNasDuasPrimeirasLeituras && leituras.getAndIncrement() < 2) {
                barreira.countDown()
                barreira.await()
            }
            return snap
        }

        override fun commitApplied(
            loaded: LoadedEnrichment,
            next: OrderEnrichment,
            resultId: UUID,
            task: EnrichmentTask,
        ) {
            synchronized(lock) {
                if (conflitoSempre || version != loaded.version) {
                    throw OrderVersionConflict(loaded.orderId)
                }
                version += 1
                state = next
                results += resultId
                saves += 1
            }
        }

        override fun commitIgnored(orderId: UUID, resultId: UUID, task: EnrichmentTask) {
            synchronized(lock) {
                if (resultId in results) throw ResultAlreadyApplied(resultId)
                results += resultId
            }
        }
    }
}
