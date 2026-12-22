package com.bonespirito.products.application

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
 * Uma linha de `productSnapshots`. `status` é o texto `ACTIVE` ou `INACTIVE`,
 * que é o que o `ResultRecordMapper` do DE-5 lê.
 */
data class ProductSnapshotLine(
    val sku: String,
    val name: String,
    val category: String,
    val status: String,
)

/** O que vai para o tópico. Falha de cadastro não carrega payload. */
sealed interface PublishedResult {
    val key: ResultKey

    data class Success(
        override val key: ResultKey,
        val lines: List<ProductSnapshotLine>,
    ) : PublishedResult

    data class Failure(
        override val key: ResultKey,
        val failureReason: String,
    ) : PublishedResult
}

fun interface ResultPublisher {
    fun publish(result: PublishedResult)
}
