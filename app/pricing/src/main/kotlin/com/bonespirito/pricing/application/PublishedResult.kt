package com.bonespirito.pricing.application

import java.time.Instant
import java.util.UUID

/** Chave comum do envelope, igual para sucesso e falha. */
data class ResultKey(
    val orderId: UUID,
    val resultId: UUID,
    val workflowTaskId: String,
    val attempt: Int,
    val occurredAt: Instant,
)

/**
 * Uma linha de `unitPrices`. `unitPrice` é texto decimal, por exemplo `12.50`,
 * porque o `ResultRecordMapper` do DE-5 faz `BigDecimal(texto)`.
 */
data class UnitPriceLine(
    val sku: String,
    val unitPrice: String,
    val currency: String,
)

/** O que vai para o tópico. SKU sem preço não carrega payload. */
sealed interface PublishedResult {
    val key: ResultKey

    data class Success(
        override val key: ResultKey,
        val lines: List<UnitPriceLine>,
    ) : PublishedResult

    data class Failure(
        override val key: ResultKey,
        val failureReason: String,
    ) : PublishedResult
}

fun interface ResultPublisher {
    fun publish(result: PublishedResult)
}
