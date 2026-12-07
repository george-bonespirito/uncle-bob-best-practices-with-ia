package com.bonespirito.order.domain.policy

import com.bonespirito.order.domain.OrderStatus
import com.bonespirito.order.domain.OrderStatus.AWAITING_MASTER_DATA
import com.bonespirito.order.domain.OrderStatus.PROCESSING

/**
 * Área 1 da ADR order/0005: a transição de Order Status que esta fatia usa.
 * O par válido aqui é PROCESSING ↔ AWAITING_MASTER_DATA (ADR 0011 e 0021).
 * Qualquer outro destino pedido por esta regra não acontece. As demais
 * saídas do glossário entram na fatia que as executa.
 */
fun moveOrderStatus(from: OrderStatus, to: OrderStatus): OrderStatus {
    val allowed = when (from) {
        PROCESSING -> to == AWAITING_MASTER_DATA
        AWAITING_MASTER_DATA -> to == PROCESSING
        else -> false
    }
    return if (allowed) to else from
}
