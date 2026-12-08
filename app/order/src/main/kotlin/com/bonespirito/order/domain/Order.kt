package com.bonespirito.order.domain

import jakarta.persistence.CascadeType
import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.Embedded
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.OneToMany
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.time.Instant
import java.util.UUID

enum class OrderStatus {
    PENDING,
    PROCESSING,
    AWAITING_MASTER_DATA,
    INVOICING,
    COMPLETED,
    COMPENSATING,
    CANCELLED,
    COMPENSATION_FAILED,
}

@Embeddable
data class SourceOrderReference(
    val sourceSystemCode: String,
    val sourceOrderNumber: String,
)

@Entity
@Table(name = "orders")
class Order(
    @Id
    val id: UUID = UUID.randomUUID(),

    val sourceOrderReference: SourceOrderReference,
    val customerId: UUID,
    val orderCreatedAt: Instant,

    @Enumerated(EnumType.STRING)
    var status: OrderStatus = OrderStatus.PENDING,

    @OneToMany(mappedBy = "order", cascade = [CascadeType.ALL], orphanRemoval = true)
    val items: MutableList<OrderItem> = mutableListOf(),
) {
    @Version
    var version: Long = 0

    /**
     * Sobe a cada mudança de item. O Hibernate não suja o Order quando só
     * o OrderItem muda, e sem esta marca o @Version não sobe (ADR 0021 §5).
     */
    @Column(name = "item_write_mark")
    var itemWriteMark: Long = 0
        protected set

    /** Nulo até o SUCCESS da Customer Enrichment (PRD). Quem aplica é o DE-3. */
    @Embedded
    var customerSnapshot: CustomerSnapshot? = null

    fun noteItemChange() {
        itemWriteMark += 1
    }
}
