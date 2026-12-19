package com.bonespirito.customers.infra.kafka

import com.bonespirito.customers.application.PublishedResult
import com.bonespirito.customers.application.ResultKey
import com.bonespirito.customers.application.TechnicalFailure
import com.bonespirito.customers.infra.avro.CustomerResultCodec
import com.bonespirito.customers.infra.registry.HttpSchemaCatalog
import com.bonespirito.customers.infra.registry.SchemaCatalog
import org.apache.kafka.clients.producer.MockProducer
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.apache.kafka.common.serialization.StringSerializer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.net.ConnectException
import java.time.Instant
import java.util.UUID

/** Sem Kafka embutido: o check cobre a chave e o registro fora do ar. */
class KafkaResultPublisherRulesTest {
    @Test
    fun `a chave publicada e o resultId e nao o orderId`() {
        val producer = producer()
        try {
            KafkaResultPublisher(producer, CustomerResultCodec(SchemaCatalog { SCHEMA_ID })).publish(success())
            val record = producer.history().single()
            assertThat(record.key()).isEqualTo(RESULT_ID)
            assertThat(record.key()).isNotEqualTo(ORDER_ID)
            assertThat(record.topic()).isEqualTo(KafkaResultPublisher.TOPIC)
        } finally {
            producer.close()
        }
    }

    @Test
    fun `registro em porta fechada vira falha tecnica e nao envia`() {
        val producer = producer()
        try {
            val codec = CustomerResultCodec(HttpSchemaCatalog("http://127.0.0.1:1"))
            assertThatThrownBy { KafkaResultPublisher(producer, codec).publish(success()) }
                .isInstanceOf(TechnicalFailure::class.java)
                .hasCauseInstanceOf(ConnectException::class.java)
            assertThat(producer.history()).isEmpty()
        } finally {
            producer.close()
        }
    }

    private fun producer() = MockProducer(true, StringSerializer(), ByteArraySerializer())

    private fun success() = PublishedResult.Success(
        key = ResultKey(
            orderId = UUID.fromString(ORDER_ID),
            resultId = UUID.fromString(RESULT_ID),
            workflowTaskId = "task-9",
            attempt = 1,
            occurredAt = Instant.parse("2026-12-15T12:00:00Z"),
        ),
        legalName = "Ada Lovelace",
        document = "52998224725",
        defaultDeliveryAddressId = UUID.fromString("33333333-3333-3333-3333-333333333333"),
    )

    private companion object {
        const val SCHEMA_ID = 4L
        const val ORDER_ID = "11111111-1111-1111-1111-111111111111"
        const val RESULT_ID = "22222222-2222-2222-2222-222222222222"
    }
}
