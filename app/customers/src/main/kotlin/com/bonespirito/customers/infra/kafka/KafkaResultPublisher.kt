package com.bonespirito.customers.infra.kafka

import com.bonespirito.customers.application.PublishedResult
import com.bonespirito.customers.application.ResultPublisher
import com.bonespirito.customers.application.TechnicalFailure
import com.bonespirito.customers.infra.avro.CustomerResultCodec
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerRecord
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Publica no tópico que o DE-5 já consome. A chave é o orderId. */
class KafkaResultPublisher(
    private val kafka: KafkaProducer<String, ByteArray>,
    private val codec: CustomerResultCodec,
    private val topic: String = TOPIC,
) : ResultPublisher {
    override fun publish(result: PublishedResult) {
        try {
            val sent = kafka.send(ProducerRecord(topic, result.key.orderId.toString(), codec.bytes(result)))
            sent.get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw TechnicalFailure(error)
        } catch (error: ExecutionException) {
            throw TechnicalFailure(error)
        } catch (error: TimeoutException) {
            throw TechnicalFailure(error)
        }
    }

    companion object {
        const val TOPIC = "order.customer-enrichment.result"
        const val SEND_TIMEOUT_SECONDS = 10L
    }
}
