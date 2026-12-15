package com.bonespirito.customers.application

import com.bonespirito.customers.domain.Customer
import java.util.UUID

/**
 * Leitura do cadastro deste contexto. Null é Customer Not Found.
 * Falha de banco sobe: não é cadastro ausente.
 */
fun interface CustomerCatalog {
    fun find(customerId: UUID): Customer?
}
