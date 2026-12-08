package com.bonespirito.order.integration

import com.bonespirito.order.application.ApplyProcessingResult
import com.bonespirito.order.application.ApplyProcessingResultService
import com.bonespirito.order.application.InvalidProcessingResult
import com.bonespirito.order.application.OrderVersionConflict
import com.bonespirito.order.application.ProcessingResultCommand
import com.bonespirito.order.application.port.EnrichmentUnitOfWork
import com.bonespirito.order.application.port.LoadedEnrichment
import com.bonespirito.order.application.port.OrderRepository
import com.bonespirito.order.domain.Order
import com.bonespirito.order.domain.OrderItem
import com.bonespirito.order.domain.OrderStatus.AWAITING_MASTER_DATA
import com.bonespirito.order.domain.OrderStatus.PROCESSING
import com.bonespirito.order.domain.SourceOrderReference
import com.bonespirito.order.domain.policy.CUSTOMER_NOT_FOUND
import com.bonespirito.order.domain.policy.CustomerSnapshotData
import com.bonespirito.order.domain.policy.EnrichmentDecision
import com.bonespirito.order.domain.policy.EnrichmentOutcome.FAILURE
import com.bonespirito.order.domain.policy.EnrichmentOutcome.SUCCESS
import com.bonespirito.order.domain.policy.EnrichmentResult
import com.bonespirito.order.domain.policy.EnrichmentTask.CUSTOMER
import com.bonespirito.order.domain.policy.EnrichmentTask.PRODUCT
import com.bonespirito.order.domain.policy.PRODUCT_NOT_FOUND
import com.bonespirito.order.domain.policy.decideDataEnrichment
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.transaction.support.TransactionOperations
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * O caso de uso contra o banco de verdade. Roda no `check` (H2) e de novo
 * no `integrationTest` (PostgreSQL 18.7), porque a suíte é a mesma.
 */
@SpringBootTest
class ApplyProcessingResultPersistenceTest {

    @Autowired
    private lateinit var service: ApplyProcessingResult

    @Autowired
    private lateinit var orders: OrderRepository

    @Autowired
    private lateinit var work: EnrichmentUnitOfWork

    @Autowired
    private lateinit var transactions: TransactionOperations

    private val addressId = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc")

    @Test
    fun `grava com a version do agregado e o mesmo resultId nao incrementa`() {
        val order = orders.save(novoPedido())
        val resultId = UUID.randomUUID()

        service.apply(cliente(order.id, resultId))
        val gravado = orders.findById(order.id)!!

        assertThat(gravado.version).isEqualTo(order.version + 1)
        assertThat(gravado.customerSnapshot?.legalName).isEqualTo("Ada")
        assertThat(gravado.customerSnapshot?.document).isEqualTo("12345678901")

        service.apply(cliente(order.id, resultId))
        val deNovo = orders.findById(order.id)!!
        assertThat(deNovo.version).isEqualTo(gravado.version)
        assertThat(deNovo.customerSnapshot?.legalName).isEqualTo("Ada")
    }

    @Test
    fun `FAILURE depois do SUCCESS da mesma task nao muda o que ja foi gravado`() {
        val order = orders.save(novoPedido())
        service.apply(cliente(order.id, UUID.randomUUID()))
        val depois = orders.findById(order.id)!!

        service.apply(
            ProcessingResultCommand(
                UUID.randomUUID(),
                order.id,
                EnrichmentResult(CUSTOMER, FAILURE, failureCode = CUSTOMER_NOT_FOUND),
            ),
        )

        val atual = orders.findById(order.id)!!
        assertThat(atual.version).isEqualTo(depois.version)
        assertThat(atual.status).isEqualTo(PROCESSING)
        assertThat(atual.customerSnapshot?.legalName).isEqualTo("Ada")
    }

    @Test
    fun `SUCCESS invalido nao grava snapshot nem resultId`() {
        val order = orders.save(novoPedido())
        val resultId = UUID.randomUUID()

        assertThatThrownBy {
            service.apply(ProcessingResultCommand(resultId, order.id, EnrichmentResult(CUSTOMER, SUCCESS)))
        }.isInstanceOf(InvalidProcessingResult::class.java)

        val atual = orders.findById(order.id)!!
        assertThat(atual.version).isEqualTo(order.version)
        assertThat(atual.customerSnapshot).isNull()
        assertThat(work.alreadyApplied(resultId)).isFalse()
        assertThatThrownBy {
            service.apply(ProcessingResultCommand(resultId, order.id, EnrichmentResult(CUSTOMER, SUCCESS)))
        }.isInstanceOf(InvalidProcessingResult::class.java)
    }

    @Test
    fun `o adapter recusa gravar em cima de uma version que ja mudou`() {
        val order = orders.save(novoPedido())
        val stale = work.load(order.id)!!
        service.apply(cliente(order.id, UUID.randomUUID()))
        val failure = EnrichmentResult(PRODUCT, FAILURE, failureCode = PRODUCT_NOT_FOUND)
        val next = (decideDataEnrichment(stale.state, failure) as EnrichmentDecision.Applied).order

        assertThatThrownBy {
            transactions.executeWithoutResult {
                work.commitApplied(stale, next, UUID.randomUUID(), PRODUCT)
            }
        }.isInstanceOf(OrderVersionConflict::class.java)

        val atual = orders.findById(order.id)!!
        assertThat(atual.customerSnapshot?.legalName).isEqualTo("Ada")
        assertThat(atual.status).isEqualTo(PROCESSING)
        assertThat(atual.status).isNotEqualTo(AWAITING_MASTER_DATA)
    }

    @Test
    fun `dois primeiros resultados do mesmo Order em paralelo ficam os dois`() {
        val order = orders.save(novoPedido())
        val corrida = ApplyProcessingResultService(BarreiraNaLeitura(work), transactions)
        val erros = ConcurrentLinkedQueue<Throwable>()
        val cliente = Thread {
            runCatching { corrida.apply(cliente(order.id, UUID.randomUUID())) }
                .onFailure { erros.add(it) }
        }
        val produto = Thread {
            runCatching {
                corrida.apply(
                    ProcessingResultCommand(
                        UUID.randomUUID(),
                        order.id,
                        EnrichmentResult(PRODUCT, FAILURE, failureCode = PRODUCT_NOT_FOUND),
                    ),
                )
            }.onFailure { erros.add(it) }
        }

        cliente.start()
        produto.start()
        assertThat(cliente.join(Duration.ofSeconds(10))).isTrue()
        assertThat(produto.join(Duration.ofSeconds(10))).isTrue()

        assertThat(erros).isEmpty()
        val atual = work.load(order.id)!!
        assertThat(atual.state.customerSnapshot?.legalName).isEqualTo("Ada")
        assertThat(atual.state.tasks.getValue(CUSTOMER).successApplied).isTrue()
        assertThat(atual.state.tasks.getValue(PRODUCT).missingMasterData).isTrue()
        assertThat(atual.state.status).isEqualTo(AWAITING_MASTER_DATA)
        assertThat(atual.version).isEqualTo(2)
    }

    @Test
    fun `documento de 21 caracteres sai como erro de dado sem nova tentativa`() {
        val order = orders.save(novoPedido())
        val leituras = AtomicInteger(0)
        val porta = object : EnrichmentUnitOfWork by work {
            override fun load(orderId: UUID): LoadedEnrichment? {
                leituras.incrementAndGet()
                return work.load(orderId)
            }
        }
        val caso = ApplyProcessingResultService(porta, transactions)
        val documento = "123456789012345678901"

        assertThatThrownBy {
            caso.apply(cliente(order.id, UUID.randomUUID(), documento))
        }.isInstanceOf(DataIntegrityViolationException::class.java)

        assertThat(leituras.get()).isEqualTo(1)
        val atual = work.load(order.id)!!
        assertThat(atual.state.customerSnapshot).isNull()
        assertThat(atual.state.status).isEqualTo(PROCESSING)
        assertThat(atual.version).isEqualTo(order.version)
    }

    private fun cliente(orderId: UUID, resultId: UUID, document: String = "12345678901") = ProcessingResultCommand(
        resultId,
        orderId,
        EnrichmentResult(
            CUSTOMER,
            SUCCESS,
            customer = CustomerSnapshotData("Ada", document, addressId),
        ),
    )

    private fun novoPedido(): Order = Order(
        sourceOrderReference = SourceOrderReference("SAP", "DE3-${UUID.randomUUID()}"),
        customerId = UUID.randomUUID(),
        orderCreatedAt = Instant.parse("2026-12-07T12:00:00Z"),
        status = PROCESSING,
    ).also { order ->
        order.items.add(OrderItem(order = order, sku = "SKU-1", quantity = 1))
        order.items.add(OrderItem(order = order, sku = "SKU-2", quantity = 1))
    }

    /**
     * As duas primeiras leituras esperam uma pela outra, para as duas
     * transações partirem da mesma version. A gravação segue no adapter real.
     */
    private class BarreiraNaLeitura(
        private val delegate: EnrichmentUnitOfWork,
    ) : EnrichmentUnitOfWork by delegate {
        private val leituras = AtomicInteger(0)
        private val latch = CountDownLatch(2)

        override fun load(orderId: UUID): LoadedEnrichment? {
            val loaded = delegate.load(orderId)
            if (leituras.getAndIncrement() < 2) {
                latch.countDown()
                check(latch.await(10, TimeUnit.SECONDS)) {
                    "a outra escrita não chegou na leitura"
                }
            }
            return loaded
        }
    }
}
