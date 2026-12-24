package com.bonespirito.pricing.infra.persistence

import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository

/**
 * O preço fica em texto. `numeric` do banco perderia a escala de `12.50`,
 * e o mapper do DE-5 faz `BigDecimal` desse texto.
 */
@Entity
@Table(name = "unit_price")
class UnitPriceRow(
    @Id
    val sku: String = "",
    val amount: String = "",
    val currency: String = "",
)

interface UnitPriceRows : JpaRepository<UnitPriceRow, String>
