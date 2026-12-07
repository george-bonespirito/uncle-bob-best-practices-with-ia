package com.bonespirito.order.domain.policy

import com.bonespirito.order.domain.OrderStatus.AWAITING_MASTER_DATA
import com.bonespirito.order.domain.OrderStatus.CANCELLED
import com.bonespirito.order.domain.OrderStatus.COMPENSATING
import com.bonespirito.order.domain.OrderStatus.COMPENSATION_FAILED
import com.bonespirito.order.domain.OrderStatus.COMPLETED
import com.bonespirito.order.domain.OrderStatus.INVOICING
import com.bonespirito.order.domain.OrderStatus.PENDING
import com.bonespirito.order.domain.OrderStatus.PROCESSING
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class OrderStatusTransitionTest {

    @Test
    fun `PROCESSING vai para AWAITING_MASTER_DATA`() {
        assertThat(moveOrderStatus(PROCESSING, AWAITING_MASTER_DATA)).isEqualTo(AWAITING_MASTER_DATA)
    }

    @Test
    fun `AWAITING_MASTER_DATA volta para PROCESSING`() {
        assertThat(moveOrderStatus(AWAITING_MASTER_DATA, PROCESSING)).isEqualTo(PROCESSING)
    }

    @Test
    fun `destino fora do par da Data Enrichment nao acontece`() {
        assertThat(moveOrderStatus(PROCESSING, CANCELLED)).isEqualTo(PROCESSING)
        assertThat(moveOrderStatus(AWAITING_MASTER_DATA, CANCELLED)).isEqualTo(AWAITING_MASTER_DATA)
        assertThat(moveOrderStatus(PROCESSING, PROCESSING)).isEqualTo(PROCESSING)
        assertThat(moveOrderStatus(AWAITING_MASTER_DATA, AWAITING_MASTER_DATA)).isEqualTo(AWAITING_MASTER_DATA)
    }

    @Test
    fun `status fora do par nao sai do lugar`() {
        listOf(PENDING, INVOICING, COMPLETED, COMPENSATING, CANCELLED, COMPENSATION_FAILED).forEach { status ->
            assertThat(moveOrderStatus(status, AWAITING_MASTER_DATA)).isEqualTo(status)
            assertThat(moveOrderStatus(status, PROCESSING)).isEqualTo(status)
        }
    }
}
