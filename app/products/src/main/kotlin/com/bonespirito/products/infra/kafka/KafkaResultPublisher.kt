package com.bonespirito.products.infra.kafka

import com.bonespirito.products.application.PublishedResult
import com.bonespirito.products.application.ResultPublisher
import com.bonespirito.products.application.TechnicalFailure
import com.bonespirito.products.infra.avro.ProductResultCodec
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
    private val codec: ProductResultCodec,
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
        const val TOPIC = "order.product-enrichment.result"
        const val SEND_TIMEOUT_SECONDS = 10L
    }
}
