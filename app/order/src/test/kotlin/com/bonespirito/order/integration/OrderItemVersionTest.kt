package com.bonespirito.order.integration

import com.bonespirito.order.application.port.OrderRepository
import com.bonespirito.order.domain.Order
import com.bonespirito.order.domain.OrderItem
import com.bonespirito.order.domain.OrderStatus.PROCESSING
import com.bonespirito.order.domain.ProductSnapshot
import com.bonespirito.order.domain.SourceOrderReference
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.support.TransactionOperations
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A armadilha da ADR 0021 §5. O teste de controle não passa pelos setters:
 * eles é que forçam o version. Ele passa porque afirma a perda.
 */
@SpringBootTest
class OrderItemVersionTest {

    @Autowired
    private lateinit var orders: OrderRepository

    @Autowired
    private lateinit var entityManager: EntityManager

    @Autowired
    private lateinit var transactions: TransactionOperations

    @Test
    fun `mudar so o item sobe a version do Order em 1`() {
        val order = orders.save(pedido())
        val inicio = orders.findById(order.id)!!.version

        transactions.executeWithoutResult {
            val managed = orders.findById(order.id)!!
            val item = managed.items.first { it.sku == "SKU-1" }
            item.unitPrice = BigDecimal("10.00")
            item.currency = "BRL"
            orders.save(managed)
        }

        val atual = orders.findById(order.id)!!
        val mudado = atual.items.first { it.sku == "SKU-1" }
        assertThat(atual.version).isEqualTo(inicio + 1)
        assertThat(mudado.unitPrice).isEqualByComparingTo("10.00")
        assertThat(mudado.currency).isEqualTo("BRL")
        assertThat(atual.items.first { it.sku == "SKU-2" }.unitPrice).isNull()
    }

    @Test
    fun `sem o bump, product e pricing na mesma version apagam um ao outro`() {
        val order = orders.save(pedido())
        val inicio = orders.findById(order.id)!!.version
        val prontos = CountDownLatch(2)
        val erros = ConcurrentLinkedQueue<Throwable>()

        val produto = Thread {
            escreverSemBump(order.id, erros, prontos) { item ->
                campo(item, "productSnapshot", ProductSnapshot("Parafuso", "Ferragens"))
            }
        }
        val preco = Thread {
            escreverSemBump(order.id, erros, prontos) { item ->
                campo(item, "unitPrice", BigDecimal("9.90"))
            }
        }
        produto.start()
        preco.start()
        assertThat(produto.join(Duration.ofSeconds(10))).isTrue()
        assertThat(preco.join(Duration.ofSeconds(10))).isTrue()

        val atual = orders.findById(order.id)!!
        val item = atual.items.first { it.sku == "SKU-1" }
        val produtoFicou = item.productSnapshot?.name == "Parafuso"
        val precoFicou = item.unitPrice?.compareTo(BigDecimal("9.90")) == 0
        assertThat(erros).isEmpty()
        assertThat(atual.version).isEqualTo(inicio)
        assertThat(produtoFicou).isNotEqualTo(precoFicou)
    }

    private fun escreverSemBump(
        orderId: UUID,
        erros: ConcurrentLinkedQueue<Throwable>,
        prontos: CountDownLatch,
        mudar: (OrderItem) -> Unit,
    ) {
        try {
            transactions.executeWithoutResult {
                val managed = entityManager.find(Order::class.java, orderId)
                val item = managed.items.first { it.sku == "SKU-1" }
                mudar(item)
                prontos.countDown()
                check(prontos.await(10, TimeUnit.SECONDS)) { "a outra escrita não carregou o item" }
                entityManager.flush()
            }
        } catch (erro: Throwable) {
            erros.add(erro)
            prontos.countDown()
        }
    }

    private fun campo(item: OrderItem, nome: String, valor: Any) {
        val field = OrderItem::class.java.getDeclaredField(nome)
        field.isAccessible = true
        field.set(item, valor)
    }

    private fun pedido(): Order = Order(
        sourceOrderReference = SourceOrderReference("SAP", "DE4-${UUID.randomUUID()}"),
        customerId = UUID.randomUUID(),
        orderCreatedAt = Instant.parse("2026-12-08T00:00:00Z"),
        status = PROCESSING,
    ).also { order ->
        order.items.add(OrderItem(order = order, sku = "SKU-1", quantity = 1))
        order.items.add(OrderItem(order = order, sku = "SKU-2", quantity = 1))
    }
}
