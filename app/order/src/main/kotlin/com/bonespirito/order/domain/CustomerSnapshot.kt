package com.bonespirito.order.domain

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import java.util.UUID

/**
 * Snapshot do Customer no Order (PRD): nome legal, documento e o endereço de
 * entrega padrão. No Customers o endereço ainda só tem identidade — o conteúdo
 * postal não está decidido — então o snapshot guarda esse id.
 */
@Embeddable
data class CustomerSnapshot(
    @Column(name = "customer_legal_name", length = 200)
    val legalName: String? = null,
    @Column(name = "customer_document", length = 20)
    val document: String? = null,
    @Column(name = "customer_default_delivery_address_id")
    val defaultDeliveryAddressId: UUID? = null,
)
