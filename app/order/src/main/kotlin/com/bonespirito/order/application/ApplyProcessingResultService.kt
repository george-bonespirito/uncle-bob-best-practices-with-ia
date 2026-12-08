package com.bonespirito.order.application

import com.bonespirito.order.application.port.EnrichmentUnitOfWork
import com.bonespirito.order.application.port.LoadedEnrichment
import com.bonespirito.order.domain.policy.EnrichmentDecision
import com.bonespirito.order.domain.policy.decideDataEnrichment
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionOperations

/**
 * Cada tentativa abre a própria transação. No conflito, recarrega e reaplica
 * só este resultado, até [VERSION_CONFLICT_ATTEMPT_LIMIT]. O pool tem o
 * próprio limite de 3 reivindicações da linha; aqui o teto também é 3.
 */
@Service
class ApplyProcessingResultService(
    private val work: EnrichmentUnitOfWork,
    private val transactions: TransactionOperations,
) : ApplyProcessingResult {

    override fun apply(command: ProcessingResultCommand): Int {
        repeat(VERSION_CONFLICT_ATTEMPT_LIMIT) { attempt ->
            val finished = finish(command, attempt)
            if (finished != null) {
                return finished
            }
        }
        error("o teto de conflito de version não encerrou a tentativa")
    }

    private fun finish(command: ProcessingResultCommand, attempt: Int): Int? =
        try {
            transactions.executeWithoutResult { applyOnce(command) }
            attempt + 1
        } catch (_: ResultAlreadyApplied) {
            attempt + 1
        } catch (conflict: OrderVersionConflict) {
            if (attempt == VERSION_CONFLICT_ATTEMPT_LIMIT - 1) {
                throw VersionConflictLimitReached(command.resultId, VERSION_CONFLICT_ATTEMPT_LIMIT, conflict)
            }
            null
        }

    private fun applyOnce(command: ProcessingResultCommand) {
        val loaded = loadedOrThrow(command)
        when (val decision = decideDataEnrichment(loaded.state, command.enrichment)) {
            is EnrichmentDecision.Applied ->
                work.commitApplied(loaded, decision.order, command.resultId, command.enrichment.task)
            EnrichmentDecision.Ignored ->
                work.commitIgnored(loaded.orderId, command.resultId, command.enrichment.task)
            is EnrichmentDecision.Invalid ->
                throw InvalidProcessingResult(command.resultId, decision.reason)
        }
    }

    private fun loadedOrThrow(command: ProcessingResultCommand): LoadedEnrichment {
        if (work.alreadyApplied(command.resultId)) {
            throw ResultAlreadyApplied(command.resultId)
        }
        return work.load(command.orderId) ?: throw OrderNotFound(command.orderId)
    }

    private companion object {
        const val VERSION_CONFLICT_ATTEMPT_LIMIT = 3
    }
}
