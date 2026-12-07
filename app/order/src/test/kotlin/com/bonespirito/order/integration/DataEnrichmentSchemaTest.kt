package com.bonespirito.order.integration

import com.bonespirito.order.application.port.OrderRepository
import com.bonespirito.order.domain.CustomerSnapshot
import com.bonespirito.order.domain.FulfillmentStatus.FULFILLED
import com.bonespirito.order.domain.FulfillmentStatus.NOT_FULFILLED
import com.bonespirito.order.domain.NotFulfilledReason.PRODUCT_INACTIVE
import com.bonespirito.order.domain.Order
import com.bonespirito.order.domain.OrderItem
import com.bonespirito.order.domain.ProductSnapshot
import com.bonespirito.order.domain.SourceOrderReference
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import java.math.BigDecimal
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/**
 * A V6 acrescenta as colunas da Data Enrichment. Roda no `check` (H2) e de
 * novo no `integrationTest` (PostgreSQL 18.7), porque a suíte é a mesma.
 */
@SpringBootTest
class DataEnrichmentSchemaTest {

    @Autowired
    private lateinit var dataSource: DataSource

    @Autowired
    private lateinit var orders: OrderRepository

    @Test
    fun `V6 deixa as colunas da Data Enrichment nulas ate a etapa rodar`() {
        dataSource.connection.use { connection ->
            assertNullable(
                connection,
                "orders",
                listOf("customer_legal_name", "customer_document", "customer_default_delivery_address_id"),
            )
            assertNullable(
                connection,
                "order_items",
                listOf(
                    "product_name",
                    "product_category",
                    "unit_price",
                    "currency",
                    "fulfillment_status",
                    "not_fulfilled_reason",
                ),
            )
        }

        val saved = orders.save(orderWithoutEnrichment())
        dataSource.connection.use { connection ->
            assertThat(orderColumn(connection, "customer_legal_name", saved.id)).isNull()
            assertThat(orderColumn(connection, "customer_document", saved.id)).isNull()
            assertThat(itemColumn(connection, "product_name", saved.id, "SKU-1")).isNull()
            assertThat(itemColumn(connection, "unit_price", saved.id, "SKU-1")).isNull()
            assertThat(itemColumn(connection, "fulfillment_status", saved.id, "SKU-1")).isNull()
        }
    }

    @Test
    fun `o agregado grava snapshot embedded, preco e atendimento nas colunas da V6`() {
        val addressId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
        val order = orderWithoutEnrichment()
        order.customerSnapshot = CustomerSnapshot("Ada Lovelace", "12345678901", addressId)
        val fulfilled = OrderItem(order = order, sku = "SKU-A", quantity = 2)
        fulfilled.productSnapshot = ProductSnapshot("Parafuso", "Ferragens")
        fulfilled.unitPrice = BigDecimal("0.00")
        fulfilled.currency = "BRL"
        fulfilled.fulfillmentStatus = FULFILLED
        val skipped = OrderItem(order = order, sku = "SKU-B", quantity = 1)
        skipped.productSnapshot = ProductSnapshot("Tinta", "Acabamento")
        skipped.unitPrice = BigDecimal("12.50")
        skipped.currency = "BRL"
        skipped.fulfillmentStatus = NOT_FULFILLED
        skipped.notFulfilledReason = PRODUCT_INACTIVE
        order.items.add(fulfilled)
        order.items.add(skipped)

        val saved = orders.save(order)

        dataSource.connection.use { connection ->
            assertThat(orderColumn(connection, "customer_legal_name", saved.id)).isEqualTo("Ada Lovelace")
            assertThat(orderColumn(connection, "customer_document", saved.id)).isEqualTo("12345678901")
            assertThat(orderColumn(connection, "customer_default_delivery_address_id", saved.id))
                .isEqualTo(addressId.toString())
            assertThat(itemColumn(connection, "product_name", saved.id, "SKU-A")).isEqualTo("Parafuso")
            assertThat(itemColumn(connection, "product_category", saved.id, "SKU-A")).isEqualTo("Ferragens")
            assertThat(itemColumn(connection, "unit_price", saved.id, "SKU-A")).isEqualTo("0.00")
            assertThat(itemColumn(connection, "currency", saved.id, "SKU-A")).isEqualTo("BRL")
            assertThat(itemColumn(connection, "fulfillment_status", saved.id, "SKU-A")).isEqualTo("FULFILLED")
            assertThat(itemColumn(connection, "not_fulfilled_reason", saved.id, "SKU-A")).isNull()
            assertThat(itemColumn(connection, "fulfillment_status", saved.id, "SKU-B")).isEqualTo("NOT_FULFILLED")
            assertThat(itemColumn(connection, "not_fulfilled_reason", saved.id, "SKU-B"))
                .isEqualTo("PRODUCT_INACTIVE")
            assertThat(itemColumn(connection, "unit_price", saved.id, "SKU-B")).isEqualTo("12.50")
        }
    }

    private fun orderWithoutEnrichment(): Order = Order(
        sourceOrderReference = SourceOrderReference("SAP", "DE2-${UUID.randomUUID()}"),
        customerId = UUID.randomUUID(),
        orderCreatedAt = Instant.parse("2026-12-07T12:00:00Z"),
    ).also { order ->
        order.items.add(OrderItem(order = order, sku = "SKU-1", quantity = 1))
    }

    private fun assertNullable(connection: Connection, table: String, columns: List<String>) {
        columns.forEach { column ->
            connection.prepareStatement(
                """
                select is_nullable from information_schema.columns
                where lower(table_name) = ? and lower(column_name) = ?
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, table)
                statement.setString(2, column)
                statement.executeQuery().use { rs ->
                    assertThat(rs.next()).`as`("$table.$column existe").isTrue()
                    assertThat(rs.getString(1)).`as`("$table.$column nula").isEqualTo("YES")
                }
            }
        }
    }

    private fun orderColumn(connection: Connection, column: String, id: UUID): String? =
        query(connection, "select $column from orders where id = ?", id, null)

    private fun itemColumn(connection: Connection, column: String, id: UUID, sku: String): String? =
        query(connection, "select $column from order_items where order_id = ? and sku = ?", id, sku)

    private fun query(connection: Connection, sql: String, id: UUID, sku: String?): String? =
        connection.prepareStatement(sql).use { statement ->
            statement.setObject(1, id)
            if (sku != null) statement.setString(2, sku)
            statement.executeQuery().use { rs ->
                assertThat(rs.next()).isTrue()
                rs.getString(1)
            }
        }
}
