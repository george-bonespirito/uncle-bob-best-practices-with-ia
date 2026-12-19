package com.bonespirito.customers.infra.kafka

import com.bonespirito.customers.application.PublishedResult
import com.bonespirito.customers.application.ResultPublisher
import com.bonespirito.customers.application.TechnicalFailure
import com.bonespirito.customers.infra.avro.CustomerResultCodec
import org.apache.kafka.clients.producer.Producer
import org.apache.kafka.clients.producer.ProducerRecord
import java.util.concurrent.TimeUnit

/**
 * Publica no tópico que o DE-5 já consome.
 * A chave é o resultId. A ADR order/0003 deixa o tópico fora de partição por orderId,
 * e o consumer do DE-5 não lê a chave.
 */
class KafkaResultPublisher(
    private val kafka: Producer<String, ByteArray>,
    private val codec: CustomerResultCodec,
    private val topic: String = TOPIC,
) : ResultPublisher {
    @Suppress("TooGenericExceptionCaught")
    override fun publish(result: PublishedResult) {
        try {
            val bytes = codec.bytes(result)
            val sent = kafka.send(ProducerRecord(topic, result.key.resultId.toString(), bytes))
            sent.get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw TechnicalFailure(error)
        } catch (error: Exception) {
            throw TechnicalFailure(error)
        }
    }

    companion object {
        const val TOPIC = "order.customer-enrichment.result"
        const val SEND_TIMEOUT_SECONDS = 10L
    }
}
