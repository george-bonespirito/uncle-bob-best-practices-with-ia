package com.bonespirito.order.domain.policy

import com.bonespirito.order.domain.FulfillmentStatus.FULFILLED
import com.bonespirito.order.domain.FulfillmentStatus.NOT_FULFILLED
import com.bonespirito.order.domain.NotFulfilledReason.PRODUCT_INACTIVE
import com.bonespirito.order.domain.OrderStatus
import com.bonespirito.order.domain.OrderStatus.AWAITING_MASTER_DATA
import com.bonespirito.order.domain.OrderStatus.CANCELLED
import com.bonespirito.order.domain.OrderStatus.COMPENSATING
import com.bonespirito.order.domain.OrderStatus.COMPENSATION_FAILED
import com.bonespirito.order.domain.OrderStatus.COMPLETED
import com.bonespirito.order.domain.OrderStatus.INVOICING
import com.bonespirito.order.domain.OrderStatus.PENDING
import com.bonespirito.order.domain.OrderStatus.PROCESSING
import com.bonespirito.order.domain.policy.EnrichedProductStatus.ACTIVE
import com.bonespirito.order.domain.policy.EnrichedProductStatus.INACTIVE
import com.bonespirito.order.domain.policy.EnrichmentOutcome.FAILURE
import com.bonespirito.order.domain.policy.EnrichmentOutcome.SUCCESS
import com.bonespirito.order.domain.policy.EnrichmentTask.CUSTOMER
import com.bonespirito.order.domain.policy.EnrichmentTask.PRICING
import com.bonespirito.order.domain.policy.EnrichmentTask.PRODUCT
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.UUID

class DataEnrichmentTest {

    private val addressId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")

    @Test
    fun `SUCCESS de cliente grava o customer_snapshot e nao mexe nos itens`() {
        val order = processing(item("SKU-1"))
        val snapshot = customer("Ada Lovelace", "12345678901")

        val next = applyDataEnrichment(order, EnrichmentResult(CUSTOMER, SUCCESS, customer = snapshot))

        assertThat(next.customerSnapshot).isEqualTo(snapshot)
        assertThat(next.items).isEqualTo(order.items)
        assertThat(next.status).isEqualTo(PROCESSING)
        assertThat(next.tasks.getValue(CUSTOMER).successApplied).isTrue()
        assertThat(next.tasks.getValue(PRODUCT).successApplied).isFalse()
        assertThat(next.tasks.getValue(PRICING).successApplied).isFalse()
    }

    @Test
    fun `SUCCESS de cliente sem snapshot nao e aplicado`() {
        val order = processing(item("SKU-1"))
        val result = EnrichmentResult(CUSTOMER, SUCCESS)

        val next = applyDataEnrichment(order, result)

        assertThat(next).isEqualTo(order)
        assertThat(decideDataEnrichment(order, result))
            .isEqualTo(EnrichmentDecision.Invalid(InvalidEnrichment.CUSTOMER_SNAPSHOT_MISSING))
    }

    @Test
    fun `SUCCESS de produto grava o snapshot de cada item e separa ACTIVE de INACTIVE`() {
        val order = processing(item("SKU-A"), item("SKU-B"))
        val active = ProductSnapshotData("Parafuso", "Ferragens")
        val inactive = ProductSnapshotData("Tinta", "Acabamento")

        val next = applyDataEnrichment(
            order,
            EnrichmentResult(
                PRODUCT,
                SUCCESS,
                products = listOf(
                    ProductLine("SKU-A", active, ACTIVE),
                    ProductLine("SKU-B", inactive, INACTIVE),
                ),
            ),
        )

        val bySku = next.items.associateBy { it.sku }
        assertThat(bySku.getValue("SKU-A").product).isEqualTo(active)
        assertThat(bySku.getValue("SKU-A").fulfillmentStatus).isEqualTo(FULFILLED)
        assertThat(bySku.getValue("SKU-A").notFulfilledReason).isNull()
        assertThat(bySku.getValue("SKU-B").product).isEqualTo(inactive)
        assertThat(bySku.getValue("SKU-B").fulfillmentStatus).isEqualTo(NOT_FULFILLED)
        assertThat(bySku.getValue("SKU-B").notFulfilledReason).isEqualTo(PRODUCT_INACTIVE)
        assertThat(bySku.getValue("SKU-A").price).isNull()
        assertThat(next.status).isEqualTo(PROCESSING)
        assertThat(next.tasks.getValue(PRODUCT).successApplied).isTrue()
    }

    @Test
    fun `SUCCESS sem linha para algum SKU e invalido e nao marca a task`() {
        val order = processing(item("SKU-A"), item("SKU-B"))
        val product = EnrichmentResult(
            PRODUCT,
            SUCCESS,
            products = listOf(ProductLine("SKU-A", ProductSnapshotData("Parafuso", "Ferragens"), ACTIVE)),
        )
        val price = EnrichmentResult(
            PRICING,
            SUCCESS,
            prices = listOf(PriceLine("SKU-A", PriceSnapshot(BigDecimal("10.00"), "BRL"))),
        )

        assertThat(decideDataEnrichment(order, product))
            .isEqualTo(EnrichmentDecision.Invalid(InvalidEnrichment.PRODUCT_LINE_MISSING))
        assertThat(decideDataEnrichment(order, price))
            .isEqualTo(EnrichmentDecision.Invalid(InvalidEnrichment.PRICE_LINE_MISSING))
        assertThat(applyDataEnrichment(order, product)).isEqualTo(order)
        assertThat(applyDataEnrichment(order, price)).isEqualTo(order)
    }

    @Test
    fun `SUCCESS de preco grava unit_price e currency, e preco zero e preco`() {
        val order = processing(
            item("SKU-A").copy(fulfillmentStatus = FULFILLED),
            item("SKU-B"),
        )

        val next = applyDataEnrichment(
            order,
            EnrichmentResult(
                PRICING,
                SUCCESS,
                prices = listOf(
                    PriceLine("SKU-A", PriceSnapshot(BigDecimal("0.00"), "BRL")),
                    PriceLine("SKU-B", PriceSnapshot(BigDecimal("12.50"), "BRL")),
                ),
            ),
        )

        val bySku = next.items.associateBy { it.sku }
        assertThat(bySku.getValue("SKU-A").price?.unitPrice).isEqualByComparingTo("0.00")
        assertThat(bySku.getValue("SKU-A").price?.currency).isEqualTo("BRL")
        assertThat(bySku.getValue("SKU-A").fulfillmentStatus).isEqualTo(FULFILLED)
        assertThat(bySku.getValue("SKU-B").price?.unitPrice).isEqualByComparingTo("12.50")
        assertThat(bySku.getValue("SKU-B").price?.currency).isEqualTo("BRL")
        assertThat(bySku.getValue("SKU-B").fulfillmentStatus).isNull()
        assertThat(bySku.getValue("SKU-B").product).isNull()
        assertThat(next.tasks.getValue(PRICING).successApplied).isTrue()
        assertThat(next.tasks.getValue(PRODUCT).successApplied).isFalse()
    }

    @Test
    fun `so o codigo de cadastro ausente da propria task leva a AWAITING_MASTER_DATA`() {
        listOf(
            CUSTOMER to CUSTOMER_NOT_FOUND,
            PRODUCT to PRODUCT_NOT_FOUND,
            PRICING to PRICE_NOT_FOUND,
        ).forEach { (task, code) ->
            val next = applyDataEnrichment(processing(), EnrichmentResult(task, FAILURE, failureCode = code))
            assertThat(next.status).isEqualTo(AWAITING_MASTER_DATA)
            assertThat(next.tasks.getValue(task).missingMasterData).isTrue()
            assertThat(next.tasks.getValue(task).successApplied).isFalse()
            assertThat(next.customerSnapshot).isNull()
        }

        val timeout = EnrichmentResult(CUSTOMER, FAILURE, failureCode = "TIMEOUT", customer = customer("Ada", "1"))
        val outroCodigo = applyDataEnrichment(processing(item("SKU-1")), timeout)
        assertThat(decideDataEnrichment(processing(item("SKU-1")), timeout)).isEqualTo(EnrichmentDecision.Ignored)
        assertThat(outroCodigo.status).isEqualTo(PROCESSING)
        assertThat(outroCodigo.customerSnapshot).isNull()
        assertThat(outroCodigo.tasks.values).allMatch { !it.missingMasterData }

        val codigoDaOutraTask = applyDataEnrichment(
            processing(),
            EnrichmentResult(CUSTOMER, FAILURE, failureCode = PRODUCT_NOT_FOUND),
        )
        assertThat(codigoDaOutraTask.status).isEqualTo(PROCESSING)
        assertThat(codigoDaOutraTask.tasks.getValue(CUSTOMER).missingMasterData).isFalse()
    }

    @Test
    fun `FAILURE de cadastro ausente nao grava snapshot nem preco`() {
        val order = processing(item("SKU-1"))
        val next = applyDataEnrichment(
            order,
            EnrichmentResult(
                PRODUCT,
                FAILURE,
                failureCode = PRODUCT_NOT_FOUND,
                products = listOf(ProductLine("SKU-1", ProductSnapshotData("Parafuso", "Ferragens"), ACTIVE)),
                prices = listOf(PriceLine("SKU-1", PriceSnapshot(BigDecimal("10.00"), "BRL"))),
            ),
        )

        assertThat(next.items).isEqualTo(order.items)
        assertThat(next.status).isEqualTo(AWAITING_MASTER_DATA)
    }

    @Test
    fun `faltando cliente e produto, o SUCCESS so do cliente mantem AWAITING_MASTER_DATA`() {
        val waiting = applyDataEnrichment(
            applyDataEnrichment(processing(item("SKU-1")), failure(CUSTOMER, CUSTOMER_NOT_FOUND)),
            failure(PRODUCT, PRODUCT_NOT_FOUND),
        )
        assertThat(waiting.status).isEqualTo(AWAITING_MASTER_DATA)

        val next = applyDataEnrichment(
            waiting,
            EnrichmentResult(CUSTOMER, SUCCESS, customer = customer("Ada", "12345678901")),
        )

        assertThat(next.status).isEqualTo(AWAITING_MASTER_DATA)
        assertThat(next.customerSnapshot?.legalName).isEqualTo("Ada")
        assertThat(next.tasks.getValue(CUSTOMER).missingMasterData).isFalse()
        assertThat(next.tasks.getValue(CUSTOMER).successApplied).isTrue()
        assertThat(next.tasks.getValue(PRODUCT).missingMasterData).isTrue()
        assertThat(next.tasks.getValue(PRICING).missingMasterData).isFalse()
    }

    @Test
    fun `volta a PROCESSING so quando nenhuma das 3 tasks tem cadastro ausente`() {
        val base = listOf(CUSTOMER, PRODUCT, PRICING).fold(processing(item("SKU-1"))) { order, task ->
            applyDataEnrichment(order, failure(task, missingCode(task)))
        }
        assertThat(base.status).isEqualTo(AWAITING_MASTER_DATA)

        val semCliente = succeed(base, CUSTOMER)
        assertThat(semCliente.status).isEqualTo(AWAITING_MASTER_DATA)
        assertThat(semCliente.tasks.getValue(PRODUCT).missingMasterData).isTrue()
        assertThat(semCliente.tasks.getValue(PRICING).missingMasterData).isTrue()

        val semProduto = succeed(semCliente, PRICING)
        assertThat(semProduto.status).isEqualTo(AWAITING_MASTER_DATA)
        assertThat(semProduto.tasks.getValue(PRODUCT).missingMasterData).isTrue()

        val livre = succeed(semProduto, PRODUCT)
        assertThat(livre.status).isEqualTo(PROCESSING)
        assertThat(livre.tasks.values).allMatch { it.successApplied && !it.missingMasterData }
    }

    @Test
    fun `cada task que ainda falta segura o Order em AWAITING_MASTER_DATA`() {
        EnrichmentTask.entries.forEach { pending ->
            val waiting = applyDataEnrichment(processing(item("SKU-1")), failure(pending, missingCode(pending)))
            val others = EnrichmentTask.entries.filter { it != pending }
            val next = others.fold(waiting) { order, task -> succeed(order, task) }
            assertThat(next.status).isEqualTo(AWAITING_MASTER_DATA)
            assertThat(next.tasks.getValue(pending).missingMasterData).isTrue()
        }
    }

    @Test
    fun `depois de um SUCCESS aplicado, outro resultado da mesma task nao muda nada`() {
        val applied = applyDataEnrichment(
            processing(item("SKU-1")),
            EnrichmentResult(CUSTOMER, SUCCESS, customer = customer("Ada", "12345678901")),
        )
        val segundoSuccess = applyDataEnrichment(
            applied,
            EnrichmentResult(CUSTOMER, SUCCESS, customer = customer("Outra", "999")),
        )
        val failureDepois = applyDataEnrichment(applied, failure(CUSTOMER, CUSTOMER_NOT_FOUND))

        assertThat(decideDataEnrichment(applied, failure(CUSTOMER, CUSTOMER_NOT_FOUND)))
            .isEqualTo(EnrichmentDecision.Ignored)
        assertThat(segundoSuccess).isEqualTo(applied)
        assertThat(failureDepois).isEqualTo(applied)
        assertThat(applied.customerSnapshot?.legalName).isEqualTo("Ada")
    }

    @Test
    fun `SUCCESS de produto aplicado nao e reescrito por um resultado atrasado`() {
        val applied = applyDataEnrichment(
            processing(item("SKU-1")),
            EnrichmentResult(
                PRODUCT,
                SUCCESS,
                products = listOf(ProductLine("SKU-1", ProductSnapshotData("Parafuso", "Ferragens"), ACTIVE)),
            ),
        )
        val atrasado = applyDataEnrichment(
            applied,
            EnrichmentResult(
                PRODUCT,
                SUCCESS,
                products = listOf(ProductLine("SKU-1", ProductSnapshotData("Outro", "Outra"), INACTIVE)),
            ),
        )

        assertThat(atrasado).isEqualTo(applied)
        assertThat(atrasado.items.single().fulfillmentStatus).isEqualTo(FULFILLED)
        assertThat(atrasado.items.single().notFulfilledReason).isNull()
    }

    @Test
    fun `Order fora de PROCESSING e AWAITING_MASTER_DATA nao muda`() {
        listOf(PENDING, INVOICING, COMPLETED, COMPENSATING, CANCELLED, COMPENSATION_FAILED).forEach { status ->
            val order = processing(item("SKU-1")).copy(status = status)
            val success = applyDataEnrichment(
                order,
                EnrichmentResult(CUSTOMER, SUCCESS, customer = customer("Ada", "1")),
            )
            val failure = applyDataEnrichment(order, failure(PRODUCT, PRODUCT_NOT_FOUND))
            assertThat(decideDataEnrichment(order, failure(PRODUCT, PRODUCT_NOT_FOUND)))
                .isEqualTo(EnrichmentDecision.Ignored)
            assertThat(success).isEqualTo(order)
            assertThat(failure).isEqualTo(order)
        }
    }

    @Test
    fun `produto SUCCESS nao apaga preco ja gravado, e preco SUCCESS nao apaga o atendimento`() {
        val priced = item("SKU-1").copy(price = PriceSnapshot(BigDecimal("8.00"), "BRL"))
        val withProduct = applyDataEnrichment(
            processing(priced),
            EnrichmentResult(
                PRODUCT,
                SUCCESS,
                products = listOf(ProductLine("SKU-1", ProductSnapshotData("Parafuso", "Ferragens"), INACTIVE)),
            ),
        )
        assertThat(withProduct.items.single().price).isEqualTo(PriceSnapshot(BigDecimal("8.00"), "BRL"))
        assertThat(withProduct.items.single().fulfillmentStatus).isEqualTo(NOT_FULFILLED)

        val fulfilled = item("SKU-1").copy(
            fulfillmentStatus = FULFILLED,
            product = ProductSnapshotData("Parafuso", "Ferragens"),
        )
        val withPrice = applyDataEnrichment(
            processing(fulfilled),
            EnrichmentResult(
                PRICING,
                SUCCESS,
                prices = listOf(PriceLine("SKU-1", PriceSnapshot(BigDecimal.ZERO, "BRL"))),
            ),
        )
        assertThat(withPrice.items.single().fulfillmentStatus).isEqualTo(FULFILLED)
        assertThat(withPrice.items.single().product).isEqualTo(ProductSnapshotData("Parafuso", "Ferragens"))
        assertThat(withPrice.items.single().price?.unitPrice).isEqualByComparingTo(BigDecimal.ZERO)
    }

    private fun processing(vararg items: ItemEnrichment) = OrderEnrichment(PROCESSING, items = items.toList())

    private fun item(sku: String) = ItemEnrichment(sku)

    private fun customer(name: String, document: String) = CustomerSnapshotData(name, document, addressId)

    private fun failure(task: EnrichmentTask, code: String) = EnrichmentResult(task, FAILURE, failureCode = code)

    private fun missingCode(task: EnrichmentTask): String = when (task) {
        CUSTOMER -> CUSTOMER_NOT_FOUND
        PRODUCT -> PRODUCT_NOT_FOUND
        PRICING -> PRICE_NOT_FOUND
    }

    private fun succeed(order: OrderEnrichment, task: EnrichmentTask): OrderEnrichment = when (task) {
        CUSTOMER -> applyDataEnrichment(order, EnrichmentResult(CUSTOMER, SUCCESS, customer = customer("Ada", "1")))
        PRODUCT -> applyDataEnrichment(
            order,
            EnrichmentResult(
                PRODUCT,
                SUCCESS,
                products = listOf(ProductLine("SKU-1", ProductSnapshotData("Parafuso", "Ferragens"), ACTIVE)),
            ),
        )
        PRICING -> applyDataEnrichment(
            order,
            EnrichmentResult(
                PRICING,
                SUCCESS,
                prices = listOf(PriceLine("SKU-1", PriceSnapshot(BigDecimal.ONE, "BRL"))),
            ),
        )
    }
}
