package com.bonespirito.order.infra.kafka

import com.bonespirito.order.domain.policy.EnrichmentTask

/** Um consumer group para as três tasks da Data Enrichment (ADR raiz 0004). */
object ResultTopics {
    const val CUSTOMER = "order.customer-enrichment.result"
    const val PRODUCT = "order.product-enrichment.result"
    const val PRICING = "order.pricing.result"
    const val GROUP = "ms-order-results"

    fun task(topic: String): EnrichmentTask = when (topic) {
        CUSTOMER -> EnrichmentTask.CUSTOMER
        PRODUCT -> EnrichmentTask.PRODUCT
        PRICING -> EnrichmentTask.PRICING
        else -> throw ResultDeserializationException("topico")
    }

    fun dlt(topic: String): String = "$topic.dlt"
}
