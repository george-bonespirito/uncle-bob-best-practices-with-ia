package com.bonespirito.products.infra.persistence

import com.bonespirito.products.application.ProductCatalog
import com.bonespirito.products.application.TechnicalFailure
import com.bonespirito.products.domain.PhysicalAttributes
import com.bonespirito.products.domain.Product
import com.bonespirito.products.domain.ProductStatus
import com.bonespirito.products.domain.Sku
import org.springframework.stereotype.Component

@Component
class JpaProductCatalog(
    private val rows: ProductRows,
) : ProductCatalog {
    @Suppress("TooGenericExceptionCaught")
    override fun find(sku: Sku): Product? {
        // CannotCreateTransactionException não é DataAccessException: o pool
        // falha ao abrir a transação quando o banco está fora.
        val row = try {
            rows.findById(sku.value).orElse(null)
        } catch (error: Exception) {
            throw TechnicalFailure(error)
        } ?: return null
        return toProduct(row)
    }

    private fun toProduct(row: ProductRow): Product {
        val created = try {
            Product.create(
                sku = Sku(row.sku),
                name = row.name,
                description = row.description,
                category = row.category,
                physicalAttributes = PhysicalAttributes(
                    row.measures.weight,
                    row.measures.length,
                    row.measures.width,
                    row.measures.height,
                ),
            )
        } catch (error: IllegalArgumentException) {
            throw TechnicalFailure(error)
        }
        return when (row.status) {
            ProductStatus.ACTIVE.name -> created
            ProductStatus.INACTIVE.name -> created.deactivate()
            else -> throw TechnicalFailure(IllegalStateException("status"))
        }
    }
}
