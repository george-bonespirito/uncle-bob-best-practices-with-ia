package com.bonespirito.pricing.infra.persistence

import com.bonespirito.pricing.application.PriceCatalog
import com.bonespirito.pricing.application.TechnicalFailure
import com.bonespirito.pricing.domain.Currency
import com.bonespirito.pricing.domain.Sku
import com.bonespirito.pricing.domain.UnitPrice
import org.springframework.stereotype.Component
import java.math.BigDecimal

@Component
class JpaPriceCatalog(
    private val rows: UnitPriceRows,
) : PriceCatalog {
    @Suppress("TooGenericExceptionCaught")
    override fun find(sku: Sku): UnitPrice? {
        val row = try {
            rows.findById(sku.value).orElse(null)
        } catch (error: Exception) {
            throw TechnicalFailure(error)
        } ?: return null
        return toPrice(row)
    }

    private fun toPrice(row: UnitPriceRow): UnitPrice =
        try {
            UnitPrice(amount = BigDecimal(row.amount), currency = Currency(row.currency))
        } catch (error: IllegalArgumentException) {
            throw TechnicalFailure(error)
        }
}
