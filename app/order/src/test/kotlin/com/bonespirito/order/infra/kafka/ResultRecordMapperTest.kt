package com.bonespirito.order.infra.kafka

import com.bonespirito.order.domain.policy.EnrichmentOutcome
import com.bonespirito.order.domain.policy.EnrichmentTask
import com.bonespirito.order.support.ResultMessages
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.UUID

class ResultRecordMapperTest {
    private val mapper = ResultRecordMapper()
    private val orderId = UUID.randomUUID()
    private val resultId = UUID.randomUUID()
    private val address = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")

    @Test
    fun `a task sai do topico e o cliente do payload`() {
        val event = mapper.toEvent(
            ResultTopics.CUSTOMER,
            ResultMessages.customer(orderId, resultId, "Ada", address),
        )
        assertThat(event.command.orderId).isEqualTo(orderId)
        assertThat(event.command.resultId).isEqualTo(resultId)
        assertThat(event.command.enrichment.task).isEqualTo(EnrichmentTask.CUSTOMER)
        assertThat(event.command.enrichment.outcome).isEqualTo(EnrichmentOutcome.SUCCESS)
        assertThat(event.command.enrichment.customer?.legalName).isEqualTo("Ada")
        assertThat(event.command.enrichment.customer?.defaultDeliveryAddressId).isEqualTo(address)
        assertThat(event.attempt).isEqualTo(1)
    }

    @Test
    fun `produto e preco saem dos seus topicos`() {
        val product = mapper.toEvent(
            ResultTopics.PRODUCT,
            ResultMessages.product(orderId, resultId, "SKU-1", "Parafuso"),
        )
        val pricing = mapper.toEvent(
            ResultTopics.PRICING,
            ResultMessages.pricing(orderId, UUID.randomUUID(), "SKU-1", "12.50"),
        )
        assertThat(product.command.enrichment.task).isEqualTo(EnrichmentTask.PRODUCT)
        assertThat(product.command.enrichment.products.single().snapshot.name).isEqualTo("Parafuso")
        assertThat(pricing.command.enrichment.task).isEqualTo(EnrichmentTask.PRICING)
        assertThat(pricing.command.enrichment.prices.single().price.unitPrice.toPlainString()).isEqualTo("12.50")
    }

    @Test
    fun `failure nao leva payload`() {
        val event = mapper.toEvent(
            ResultTopics.CUSTOMER,
            ResultMessages.customerFailure(orderId, resultId, "CUSTOMER_NOT_FOUND"),
        )
        assertThat(event.command.enrichment.outcome).isEqualTo(EnrichmentOutcome.FAILURE)
        assertThat(event.command.enrichment.failureCode).isEqualTo("CUSTOMER_NOT_FOUND")
        assertThat(event.command.enrichment.customer).isNull()
    }

    @Test
    fun `topico de fora e permanente`() {
        assertThatThrownBy {
            mapper.toEvent("order.outro.result", ResultMessages.customer(orderId, resultId, "Ada", address))
        }.isInstanceOf(ResultDeserializationException::class.java)
    }
}
