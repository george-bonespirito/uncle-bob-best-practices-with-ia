package com.bonespirito.order.domain

import jakarta.persistence.Column
import jakarta.persistence.Embeddable

/**
 * Snapshot do produto no item (PRD): name e categoria. O Product Status não
 * fica gravado — na Product Enrichment ele só decide o Fulfillment Status
 * (ADR order/0012).
 */
@Embeddable
data class ProductSnapshot(
    @Column(name = "product_name", length = 200)
    val name: String? = null,
    @Column(name = "product_category", length = 100)
    val category: String? = null,
)
