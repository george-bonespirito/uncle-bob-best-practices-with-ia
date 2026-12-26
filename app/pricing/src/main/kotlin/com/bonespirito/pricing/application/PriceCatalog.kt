package com.bonespirito.pricing.application

import com.bonespirito.pricing.domain.Sku
import com.bonespirito.pricing.domain.UnitPrice

/** Porta de leitura do preço. O caso de uso não vê banco. */
fun interface PriceCatalog {
    fun find(sku: Sku): UnitPrice?
}
