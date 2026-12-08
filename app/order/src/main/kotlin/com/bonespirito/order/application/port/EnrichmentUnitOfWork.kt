package com.bonespirito.order.application.port

import com.bonespirito.order.application.OrderVersionConflict
import com.bonespirito.order.domain.policy.EnrichmentTask
import com.bonespirito.order.domain.policy.OrderEnrichment
import java.util.UUID

/**
 * Lê e grava o Order junto com o que a ADR order/0021, seção 4, deixou para
 * o DE-3: o resultId já visto e, por task, se um SUCCESS já foi aplicado.
 * [commitApplied] lança [OrderVersionConflict] quando a version lida envelheceu.
 */
interface EnrichmentUnitOfWork {
    fun alreadyApplied(resultId: UUID): Boolean

    fun load(orderId: UUID): LoadedEnrichment?

    fun commitApplied(loaded: LoadedEnrichment, next: OrderEnrichment, resultId: UUID, task: EnrichmentTask)

    fun commitIgnored(orderId: UUID, resultId: UUID, task: EnrichmentTask)
}

data class LoadedEnrichment(
    val orderId: UUID,
    val version: Long,
    val state: OrderEnrichment,
)
