package com.bonespirito.customers.infra.persistence

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

/** Linha do cadastro. O agregado de domínio não carrega JPA. */
@Entity
@Table(name = "customer")
class CustomerRow(
    @Id
    val id: UUID = UUID.randomUUID(),
    val name: String = "",
    val document: String = "",
    @Column(name = "default_delivery_address_id")
    val defaultDeliveryAddressId: UUID = UUID.randomUUID(),
)

interface CustomerRows : JpaRepository<CustomerRow, UUID>
