package com.bonespirito.order.application

import com.bonespirito.order.application.port.OrderRepository
import com.bonespirito.order.application.port.OrderUpdateQueue
import com.bonespirito.order.application.port.UpdateEvent
import org.springframework.stereotype.Service

/**
 * Grava o resultado na staging depois de conferir a chave do Order
 * (ADR order/0021, revisão de 2026-12-05). Sem regra de negócio.
 */
@Service
class StageProcessingResult(
    private val orders: OrderRepository,
    private val queue: OrderUpdateQueue,
) {
    fun stage(event: UpdateEvent): StageDecision {
        if (orders.findById(event.command.orderId) == null) {
            return StageDecision.UnknownOrder
        }
        return if (queue.enqueue(event)) StageDecision.Stored else StageDecision.Duplicate
    }
}

enum class StageDecision { Stored, Duplicate, UnknownOrder }
