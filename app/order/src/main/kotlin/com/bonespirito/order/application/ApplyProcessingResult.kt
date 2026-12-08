package com.bonespirito.order.application

import com.bonespirito.order.domain.policy.EnrichmentResult
import com.bonespirito.order.domain.policy.InvalidEnrichment
import java.util.UUID

/**
 * Aplica um resultado da Data Enrichment ao Order (ADR raiz 0009).
 * Quem chama é o pool da staging. O teste também chama, porque o consumer
 * Kafka que grava a linha é o DE-5.
 * @return quantas tentativas este resultado usou, contando o conflito de version.
 */
interface ApplyProcessingResult {
    fun apply(command: ProcessingResultCommand): Int
}

data class ProcessingResultCommand(
    val resultId: UUID,
    val orderId: UUID,
    val enrichment: EnrichmentResult,
)

/** O mesmo [ProcessingResultCommand.resultId] já foi gravado. Não é erro. */
class ResultAlreadyApplied(val resultId: UUID) : RuntimeException()

/** A version lida já não é a do banco (ADR order/0001). */
class OrderVersionConflict(val orderId: UUID, cause: Throwable? = null) : RuntimeException(cause)

/** O teto de conflitos de version estourou. O que a fila faz com isso é o DE-4. */
class VersionConflictLimitReached(
    val resultId: UUID,
    val attempts: Int,
    cause: OrderVersionConflict,
) : RuntimeException(cause)

/** SUCCESS com payload inválido. Não conta como tratado e não grava o Order. */
class InvalidProcessingResult(
    val resultId: UUID,
    val reason: InvalidEnrichment,
) : RuntimeException()

class OrderNotFound(val orderId: UUID) : RuntimeException()
