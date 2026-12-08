package com.bonespirito.order.domain

import jakarta.persistence.Column
import jakarta.persistence.Embedded
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.math.BigDecimal
import java.util.UUID

/**
 * Item do Order. Os campos da Data Enrichment nascem nulos.
 * Cada campo que muda chama [Order.noteItemChange]: sem isso o Hibernate
 * não suja o Order e o @Version não sobe (ADR order/0021, seção 5).
 */
@Entity
@Table(name = "order_items")
class OrderItem(
    @Id
    val id: UUID = UUID.randomUUID(),

    @ManyToOne
    @JoinColumn(name = "order_id")
    val order: Order,

    val sku: String,
    val quantity: Int,
) {
    @Embedded
    var productSnapshot: ProductSnapshot? = null
        set(value) = assign(field, value) { field = value }

    @Column(name = "unit_price", precision = 19, scale = 2)
    var unitPrice: BigDecimal? = null
        set(value) = assign(field, value) { field = value }

    @Column(name = "currency", length = 16)
    var currency: String? = null
        set(value) = assign(field, value) { field = value }

    @Enumerated(EnumType.STRING)
    @Column(name = "fulfillment_status", length = 20)
    var fulfillmentStatus: FulfillmentStatus? = null
        set(value) = assign(field, value) { field = value }

    @Enumerated(EnumType.STRING)
    @Column(name = "not_fulfilled_reason", length = 30)
    var notFulfilledReason: NotFulfilledReason? = null
        set(value) = assign(field, value) { field = value }

    private fun assign(current: Any?, value: Any?, write: () -> Unit) {
        if (current == value) return
        write()
        order.noteItemChange()
    }
}
