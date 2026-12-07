package com.bonespirito.order.application

import com.bonespirito.order.application.port.EnrichmentUnitOfWork
import com.bonespirito.order.application.port.LoadedEnrichment
import com.bonespirito.order.domain.policy.EnrichmentDecision
import com.bonespirito.order.domain.policy.decideDataEnrichment
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionOperations

/**
 * Cada tentativa abre a própria transação. No conflito, recarrega e reaplica
 * só este resultado, até [VERSION_CONFLICT_ATTEMPT_LIMIT]. O limite do pool
 * que devolve a linha à fila é o DE-4; aqui o teto é 3.
 */
@Service
class ApplyProcessingResultService(
    private val work: EnrichmentUnitOfWork,
    private val transactions: TransactionOperations,
) : ApplyProcessingResult {

    override fun apply(command: ProcessingResultCommand) {
        repeat(VERSION_CONFLICT_ATTEMPT_LIMIT) { attempt ->
            try {
                transactions.executeWithoutResult { applyOnce(command) }
                return
            } catch (_: ResultAlreadyApplied) {
                return
            } catch (conflict: OrderVersionConflict) {
                if (attempt == VERSION_CONFLICT_ATTEMPT_LIMIT - 1) {
                    throw VersionConflictLimitReached(command.resultId, VERSION_CONFLICT_ATTEMPT_LIMIT, conflict)
                }
            }
        }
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
