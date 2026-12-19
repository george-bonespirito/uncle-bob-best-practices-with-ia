package com.bonespirito.customers.application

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

/** O que vai para o tópico. `legalName` é o nome que o DE-5 lê; o domínio chama de `name`. */
sealed interface PublishedResult {
    val key: ResultKey

    data class Success(
        override val key: ResultKey,
        val legalName: String,
        val document: String,
        val defaultDeliveryAddressId: UUID,
    ) : PublishedResult

    data class Failure(
        override val key: ResultKey,
        val failureReason: String,
    ) : PublishedResult
}

fun interface ResultPublisher {
    fun publish(result: PublishedResult)
}
