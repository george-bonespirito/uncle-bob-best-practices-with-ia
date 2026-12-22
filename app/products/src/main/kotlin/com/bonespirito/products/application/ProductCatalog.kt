package com.bonespirito.products.application

import com.bonespirito.products.domain.Product
import com.bonespirito.products.domain.Sku

/** Porta de leitura do cadastro. O caso de uso não vê banco. */
fun interface ProductCatalog {
    fun find(sku: Sku): Product?
}
