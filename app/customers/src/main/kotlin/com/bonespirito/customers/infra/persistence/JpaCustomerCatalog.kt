package com.bonespirito.customers.infra.persistence

import com.bonespirito.customers.application.CustomerCatalog
import com.bonespirito.customers.application.TechnicalFailure
import com.bonespirito.customers.domain.Customer
import com.bonespirito.customers.domain.DeliveryAddress
import com.bonespirito.customers.domain.Document
import com.bonespirito.customers.domain.InvalidDocumentException
import org.springframework.dao.DataAccessException
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class JpaCustomerCatalog(
    private val rows: CustomerRows,
) : CustomerCatalog {
    override fun find(customerId: UUID): Customer? {
        val row = try {
            rows.findById(customerId).orElse(null)
        } catch (error: DataAccessException) {
            throw TechnicalFailure(error)
        } ?: return null
        return try {
            Customer.load(
                id = row.id,
                name = row.name,
                document = Document.of(row.document),
                defaultAddress = DeliveryAddress(row.defaultDeliveryAddressId),
            )
        } catch (error: InvalidDocumentException) {
            throw TechnicalFailure(error)
        }
    }
}
