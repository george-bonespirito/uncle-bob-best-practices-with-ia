package com.bonespirito.order.acceptance

import com.bonespirito.order.application.ApplyProcessingResult
import com.bonespirito.order.application.ProcessingResultCommand
import com.bonespirito.order.application.port.OrderRepository
import com.bonespirito.order.domain.FulfillmentStatus
import com.bonespirito.order.domain.NotFulfilledReason.PRODUCT_INACTIVE
import com.bonespirito.order.domain.Order
import com.bonespirito.order.domain.OrderItem
import com.bonespirito.order.domain.OrderStatus
import com.bonespirito.order.domain.OrderStatus.AWAITING_MASTER_DATA
import com.bonespirito.order.domain.OrderStatus.CANCELLED
import com.bonespirito.order.domain.OrderStatus.COMPENSATING
import com.bonespirito.order.domain.OrderStatus.COMPENSATION_FAILED
import com.bonespirito.order.domain.OrderStatus.PROCESSING
import com.bonespirito.order.domain.SourceOrderReference
import com.bonespirito.order.domain.policy.CUSTOMER_NOT_FOUND
import com.bonespirito.order.domain.policy.EnrichmentOutcome.FAILURE
import com.bonespirito.order.domain.policy.EnrichmentOutcome.SUCCESS
import com.bonespirito.order.domain.policy.EnrichmentResult
import com.bonespirito.order.domain.policy.EnrichmentTask
import com.bonespirito.order.domain.policy.EnrichmentTask.CUSTOMER
import com.bonespirito.order.domain.policy.EnrichmentTask.PRICING
import com.bonespirito.order.domain.policy.EnrichmentTask.PRODUCT
import com.bonespirito.order.domain.policy.EnrichedProductStatus.ACTIVE
import com.bonespirito.order.domain.policy.EnrichedProductStatus.INACTIVE
import com.bonespirito.order.domain.policy.PRICE_NOT_FOUND
import com.bonespirito.order.domain.policy.PRODUCT_NOT_FOUND
import com.bonespirito.order.domain.policy.PriceLine
import com.bonespirito.order.domain.policy.PriceSnapshot
import com.bonespirito.order.domain.policy.ProductLine
import com.bonespirito.order.domain.policy.ProductSnapshotData
import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.assertj.core.api.Assertions.assertThat
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

class DataEnrichmentSteps(
    private val applyResult: ApplyProcessingResult,
    private val orders: OrderRepository,
) {
    private lateinit var orderId: UUID
    private val inativo = mutableSetOf<Int>()

    @Given("um Order {string} em {string} com um customer_id que não existe no MS Customers")
    fun orderComClienteInexistente(numero: String, status: String) {
        criar(numero, status, listOf("SKU-1"))
    }

    @Given("um Order {string} em {string} com um SKU sem preço cadastrado no MS Pricing")
    fun orderComSkuSemPreco(numero: String, status: String) {
        criar(numero, status, listOf("SKU-1"))
    }

    @Given("um Order {string} em {string}")
    fun orderNoStatus(numero: String, status: String) {
        criar(numero, status, listOf("SKU-1"))
    }

    @Given("um Order {string} em {string} com {int} itens")
    fun orderComItens(numero: String, status: String, quantidade: Int) {
        criar(numero, status, (1..quantidade).map { "SKU-$it" })
    }

    @Given("um Order {string} com um SKU cujo Unit Price cadastrado é 0,00")
    fun orderComPrecoZero(numero: String) {
        criar(numero, PROCESSING.name, listOf("SKU-1"))
    }

    @Given("o produto do item {int} não existe no MS Products")
    fun produtoNaoExiste(@Suppress("UNUSED_PARAMETER") posicao: Int) {
        // O primeiro resultado é a falha, sem payload. O item volta no SUCCESS.
    }

    @Given("o produto do item {int} está {string} no MS Products")
    fun produtoEsta(posicao: Int, status: String) {
        if (status == "INACTIVE") inativo.add(posicao)
    }

    @When("a task {string} reporta Customer Not Found")
    fun reportaClienteInexistente(task: String) {
        assertThat(taskDe(task)).isEqualTo(CUSTOMER)
        aplicar(EnrichmentResult(CUSTOMER, FAILURE, failureCode = CUSTOMER_NOT_FOUND))
    }

    @When("a task {string} reporta Price Not Found")
    fun reportaPrecoInexistente(task: String) {
        assertThat(taskDe(task)).isEqualTo(PRICING)
        aplicar(EnrichmentResult(PRICING, FAILURE, failureCode = PRICE_NOT_FOUND))
    }

    @When("a task {string} reporta {string}")
    fun reportaCodigo(task: String, codigo: String) {
        assertThat(taskDe(task)).isEqualTo(PRODUCT)
        assertThat(codigo).isEqualTo(PRODUCT_NOT_FOUND)
        aplicar(EnrichmentResult(PRODUCT, FAILURE, failureCode = codigo))
    }

    @When("a task {string} reporta o resultado")
    fun reportaResultado(task: String) {
        assertThat(taskDe(task)).isEqualTo(PRICING)
        aplicar(
            EnrichmentResult(
                PRICING,
                SUCCESS,
                prices = listOf(PriceLine("SKU-1", PriceSnapshot(BigDecimal("0.00"), "BRL"))),
            ),
        )
    }

    @When("passa um período longo sem ninguém cadastrar o dado faltante")
    fun passaUmPeriodoLongo() {
        // Não há relógio nem rotina de cancelamento. O tempo não é uma entrada do caso de uso.
        assertThat(recarregar().status).isEqualTo(AWAITING_MASTER_DATA)
    }

    @When("o produto do item {int} é cadastrado e a task {string} é reexecutada")
    fun reexecutaProduto(posicao: Int, task: String) {
        assertThat(taskDe(task)).isEqualTo(PRODUCT)
        val itens = recarregar().items.sortedBy { it.sku }
        aplicar(
            EnrichmentResult(
                PRODUCT,
                SUCCESS,
                products = itens.mapIndexed { index, item ->
                    val qual = index + 1
                    val status = if (qual in inativo) INACTIVE else ACTIVE
                    ProductLine(item.sku, ProductSnapshotData("Produto $qual", "Categoria"), status)
                },
            ),
        )
        assertThat(posicao).isEqualTo(1)
    }

    @Then("o Order muda para {string}")
    fun orderMudaPara(status: String) {
        assertThat(recarregar().status).isEqualTo(OrderStatus.valueOf(status))
    }

    @Then("o Order muda para {string} por causa do item {int}")
    fun orderMudaPorCausaDoItem(status: String, posicao: Int) {
        val order = recarregar()
        assertThat(order.status).isEqualTo(OrderStatus.valueOf(status))
        assertThat(order.items.first { it.sku == "SKU-$posicao" }.fulfillmentStatus).isNull()
    }

    @Then("o Order não é cancelado")
    fun orderNaoECancelado() {
        assertThat(recarregar().status).isNotEqualTo(CANCELLED)
    }

    @Then("o Order não é cancelado automaticamente")
    fun orderNaoECanceladoAutomaticamente() {
        val status = recarregar().status
        assertThat(status).isEqualTo(AWAITING_MASTER_DATA)
        assertThat(status).isNotEqualTo(CANCELLED)
    }

    @Then("nenhuma ação compensatória é disparada")
    fun nenhumaCompensacao() {
        val status = recarregar().status
        assertThat(status).isNotIn(COMPENSATING, COMPENSATION_FAILED, CANCELLED)
        assertThat(status).isEqualTo(AWAITING_MASTER_DATA)
    }

    @Then("o Order permanece em {string}")
    fun orderPermanece(status: String) {
        assertThat(recarregar().status).isEqualTo(OrderStatus.valueOf(status))
    }

    @Then("o item é precificado com unit_price 0,00")
    fun itemPrecificadoComZero() {
        val item = recarregar().items.single()
        assertThat(item.unitPrice).isEqualByComparingTo("0.00")
        assertThat(item.currency).isEqualTo("BRL")
    }

    @Then("o Order não vai para {string}")
    fun orderNaoVaiPara(status: String) {
        val atual = recarregar().status
        assertThat(atual).isNotEqualTo(OrderStatus.valueOf(status))
        assertThat(atual).isEqualTo(PROCESSING)
    }

    @Then("nenhum item tem fulfillment_status ainda")
    fun nenhumAtendimento() {
        assertThat(recarregar().items).allSatisfy {
            assertThat(it.fulfillmentStatus).isNull()
            assertThat(it.notFulfilledReason).isNull()
            assertThat(it.productSnapshot).isNull()
        }
    }

    @Then("o item {int} fica com fulfillment_status {string}")
    fun itemFicaComAtendimento(posicao: Int, status: String) {
        val item = recarregar().items.first { it.sku == "SKU-$posicao" }
        val esperado = FulfillmentStatus.valueOf(status)
        assertThat(item.fulfillmentStatus).isEqualTo(esperado)
        if (esperado == FulfillmentStatus.NOT_FULFILLED) {
            assertThat(item.notFulfilledReason).isEqualTo(PRODUCT_INACTIVE)
        } else {
            assertThat(item.notFulfilledReason).isNull()
        }
    }

    @Then("o Order volta para {string}")
    fun orderVoltaPara(status: String) {
        assertThat(recarregar().status).isEqualTo(OrderStatus.valueOf(status))
    }

    private fun criar(numero: String, status: String, skus: List<String>) {
        assertThat(numero).isNotBlank()
        val order = Order(
            sourceOrderReference = SourceOrderReference("ERP", numero),
            customerId = UUID.randomUUID(),
            orderCreatedAt = Instant.parse("2026-12-07T00:00:00Z"),
            status = OrderStatus.valueOf(status),
        )
        skus.forEach { order.items.add(OrderItem(order = order, sku = it, quantity = 1)) }
        orderId = orders.save(order).id
    }

    private fun aplicar(result: EnrichmentResult) {
        applyResult.apply(ProcessingResultCommand(UUID.randomUUID(), orderId, result))
    }

    private fun recarregar(): Order = orders.findById(orderId) ?: error("pedido $orderId não está no banco")

    private fun taskDe(nome: String): EnrichmentTask = when (nome) {
        "Customer Enrichment" -> CUSTOMER
        "Product Enrichment" -> PRODUCT
        "Pricing Enrichment" -> PRICING
        else -> error("task desconhecida: $nome")
    }
}
