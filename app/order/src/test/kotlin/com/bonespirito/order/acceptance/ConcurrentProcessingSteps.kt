package com.bonespirito.order.acceptance

import com.bonespirito.order.application.ApplyProcessingResultService
import com.bonespirito.order.application.OrderUpdatePool
import com.bonespirito.order.application.ProcessingResultCommand
import com.bonespirito.order.application.port.EnrichmentUnitOfWork
import com.bonespirito.order.application.port.LoadedEnrichment
import com.bonespirito.order.application.port.OrderRepository
import com.bonespirito.order.application.port.OrderUpdateQueue
import com.bonespirito.order.application.port.UpdateEvent
import com.bonespirito.order.domain.Order
import com.bonespirito.order.domain.OrderItem
import com.bonespirito.order.domain.OrderStatus
import com.bonespirito.order.domain.OrderStatus.PROCESSING
import com.bonespirito.order.domain.SourceOrderReference
import com.bonespirito.order.domain.policy.CustomerSnapshotData
import com.bonespirito.order.domain.policy.EnrichmentOutcome.SUCCESS
import com.bonespirito.order.domain.policy.EnrichmentResult
import com.bonespirito.order.domain.policy.EnrichmentTask.CUSTOMER
import com.bonespirito.order.domain.policy.EnrichmentTask.PRICING
import com.bonespirito.order.domain.policy.EnrichmentTask.PRODUCT
import com.bonespirito.order.domain.policy.EnrichedProductStatus.ACTIVE
import com.bonespirito.order.domain.policy.PriceLine
import com.bonespirito.order.domain.policy.PriceSnapshot
import com.bonespirito.order.domain.policy.ProductLine
import com.bonespirito.order.domain.policy.ProductSnapshotData
import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.assertj.core.api.Assertions.assertThat
import org.springframework.transaction.support.TransactionOperations
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ConcurrentProcessingSteps(
    private val orders: OrderRepository,
    private val queue: OrderUpdateQueue,
    private val work: EnrichmentUnitOfWork,
    private val transactions: TransactionOperations,
) {
    private lateinit var orderId: UUID
    private var versaoInicial: Long = 0
    private val tentativas = mutableListOf<Int>()
    private val endereco = UUID.fromString("eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee")
    private val quando = Instant.parse("2026-12-08T00:00:00Z")

    @Given("um Order {string} em {string} na versão {int}")
    fun orderNaVersao(numero: String, status: String, versao: Int) {
        criar(numero, OrderStatus.valueOf(status), listOf("SKU-1"), versao)
    }

    @Given("um Order {string} em {string} na versão {int}, com {int} itens")
    fun orderNaVersaoComItens(numero: String, status: String, versao: Int, quantidade: Int) {
        criar(numero, OrderStatus.valueOf(status), (1..quantidade).map { "SKU-$it" }, versao)
    }

    @Given("um Order {string} na versão {int}")
    fun orderSoNaVersao(numero: String, versao: Int) {
        criar(numero, PROCESSING, listOf("SKU-1", "SKU-2"), versao)
    }

    @When("a task {string} e a task {string} reportam resultado para o Order concorrentemente")
    fun reportamJuntas(primeira: String, segunda: String) {
        aplicarEmParalelo(primeira, segunda)
    }

    @When("duas escritas concorrentes tentam atualizar o Order partindo da versão {int} ao mesmo tempo")
    fun duasEscritas(versao: Int) {
        assertThat(orders.findById(orderId)!!.version).isEqualTo(versao.toLong())
        aplicarEmParalelo("Product Enrichment", "Pricing")
    }

    @Then("o customer_snapshot gravado pela task {string} permanece salvo")
    fun clientePermanece(task: String) {
        assertThat(task).isEqualTo("Customer Enrichment")
        val snap = orders.findById(orderId)!!.customerSnapshot
        assertThat(snap?.legalName).isEqualTo("Ada Lovelace")
        assertThat(snap?.document).isEqualTo("12345678901")
        assertThat(snap?.defaultDeliveryAddressId).isEqualTo(endereco)
    }

    @Then("o product_snapshot gravado pela task {string} também permanece salvo")
    fun produtoDaTaskPermanece(task: String) {
        assertThat(task).isEqualTo("Product Enrichment")
        produtosSalvos(orders.findById(orderId)!!.items.size)
    }

    @Then("o product_snapshot dos {int} itens permanece salvo")
    fun produtosSalvos(quantidade: Int) {
        val items = orders.findById(orderId)!!.items
        assertThat(items).hasSize(quantidade)
        assertThat(items).allSatisfy {
            assertThat(it.productSnapshot?.name).isEqualTo("Nome ${it.sku}")
            assertThat(it.productSnapshot?.category).isEqualTo("Cat")
        }
    }

    @Then("o unit_price dos {int} itens também permanece salvo")
    fun precosSalvos(quantidade: Int) {
        val items = orders.findById(orderId)!!.items
        assertThat(items).hasSize(quantidade)
        assertThat(items).allSatisfy {
            assertThat(it.unitPrice).isEqualByComparingTo("12.50")
            assertThat(it.currency).isEqualTo("BRL")
        }
    }

    @Then("a versão do Order avança em {int}, uma vez por escrita aplicada")
    fun versaoAvanca(delta: Int) {
        assertThat(orders.findById(orderId)!!.version).isEqualTo(versaoInicial + delta)
    }

    @Then("uma escrita é aplicada primeiro e o Order avança para versão {int}")
    fun primeiraEscrita(versao: Int) {
        val final = orders.findById(orderId)!!.version
        assertThat(tentativas).containsExactlyInAnyOrder(1, 2)
        assertThat(final).isEqualTo(versao.toLong() + 1)
    }

    @Then("a outra escrita recebe conflito de versão, recarrega o Order na versão {int} e reaplica sua própria mudança")
    fun reaplicou(versao: Int) {
        assertThat(tentativas).contains(2)
        assertThat(orders.findById(orderId)!!.version - 1).isEqualTo(versao.toLong())
    }

    @Then("nenhuma das duas mudanças é perdida")
    fun nenhumaPerdida() {
        val items = orders.findById(orderId)!!.items
        assertThat(items).hasSize(2)
        assertThat(items).allSatisfy {
            assertThat(it.productSnapshot?.name).isEqualTo("Nome ${it.sku}")
            assertThat(it.unitPrice).isEqualByComparingTo("12.50")
            assertThat(it.currency).isEqualTo("BRL")
        }
    }

    private fun criar(numero: String, status: OrderStatus, skus: List<String>, versao: Int) {
        assertThat(numero).isNotBlank()
        tentativas.clear()
        val order = Order(
            sourceOrderReference = SourceOrderReference("ERP", "$numero-${UUID.randomUUID()}"),
            customerId = UUID.randomUUID(),
            orderCreatedAt = quando,
            status = status,
        )
        skus.forEach { order.items.add(OrderItem(order = order, sku = it, quantity = 1)) }
        orderId = orders.save(order).id
        var guard = 0
        while (orders.findById(orderId)!!.version < versao) {
            transactions.executeWithoutResult {
                val managed = orders.findById(orderId)!!
                managed.noteItemChange()
                orders.save(managed)
            }
            guard += 1
            check(guard <= versao + 1) { "a version não chegou em $versao" }
        }
        versaoInicial = orders.findById(orderId)!!.version
        assertThat(versaoInicial).isEqualTo(versao.toLong())
    }

    private fun aplicarEmParalelo(primeira: String, segunda: String) {
        val order = orders.findById(orderId)!!
        val eventos = listOf(primeira, segunda).mapIndexed { index, task ->
            val command = ProcessingResultCommand(UUID.randomUUID(), orderId, resultado(task, order))
            val event = UpdateEvent(command, quando.plusSeconds(index.toLong()), 1)
            assertThat(queue.enqueue(event)).isTrue()
            event
        }
        val reivindicadas = eventos.map {
            val linha = transactions.execute<com.bonespirito.order.application.port.ClaimedUpdate?> { queue.claim() }
            assertThat(linha).isNotNull
            linha!!
        }
        val corrida = ApplyProcessingResultService(BarreiraNaLeitura(work), transactions)
        val pool = OrderUpdatePool(queue, corrida, transactions)
        val erros = ConcurrentLinkedQueue<Throwable>()
        val threads = reivindicadas.map { linha ->
            Thread {
                runCatching { pool.applyClaimed(linha) }.onFailure { erros.add(it) }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { assertThat(it.join(Duration.ofSeconds(10))).isTrue() }
        assertThat(erros).isEmpty()
        tentativas += reivindicadas.map { queue.find(it.command.resultId)!!.applyAttempts }
    }

    private fun resultado(task: String, order: Order): EnrichmentResult = when (task) {
        "Customer Enrichment" -> EnrichmentResult(
            CUSTOMER,
            SUCCESS,
            customer = CustomerSnapshotData("Ada Lovelace", "12345678901", endereco),
        )
        "Product Enrichment" -> EnrichmentResult(
            PRODUCT,
            SUCCESS,
            products = order.items.map {
                ProductLine(it.sku, ProductSnapshotData("Nome ${it.sku}", "Cat"), ACTIVE)
            },
        )
        "Pricing" -> EnrichmentResult(
            PRICING,
            SUCCESS,
            prices = order.items.map { PriceLine(it.sku, PriceSnapshot(BigDecimal("12.50"), "BRL")) },
        )
        else -> error("task desconhecida: $task")
    }

    private class BarreiraNaLeitura(
        private val delegate: EnrichmentUnitOfWork,
    ) : EnrichmentUnitOfWork by delegate {
        private val leituras = AtomicInteger(0)
        private val latch = CountDownLatch(2)

        override fun load(orderId: UUID): LoadedEnrichment? {
            val loaded = delegate.load(orderId)
            if (leituras.getAndIncrement() < 2) {
                latch.countDown()
                check(latch.await(10, TimeUnit.SECONDS)) { "a outra escrita não chegou na leitura" }
            }
            return loaded
        }
    }
}
