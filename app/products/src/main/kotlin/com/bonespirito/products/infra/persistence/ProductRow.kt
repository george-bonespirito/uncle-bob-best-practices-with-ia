package com.bonespirito.products.infra.persistence

import jakarta.persistence.Embeddable
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import java.math.BigDecimal

/** Peso e dimensões na linha. O domínio continua dono da regra. */
@Embeddable
class ProductMeasures(
    val weight: BigDecimal = BigDecimal.ZERO,
    val length: BigDecimal = BigDecimal.ZERO,
    val width: BigDecimal = BigDecimal.ZERO,
    val height: BigDecimal = BigDecimal.ZERO,
)

/** Linha do cadastro. O agregado de domínio não carrega JPA. */
@Entity
@Table(name = "product")
class ProductRow(
    @Id
    val sku: String = "",
    val name: String = "",
    val description: String = "",
    val category: String = "",
    val measures: ProductMeasures = ProductMeasures(),
    val status: String = "",
)

interface ProductRows : JpaRepository<ProductRow, String>
