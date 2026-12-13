package com.bonespirito.order.infra.kafka

import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.apache.avro.generic.GenericDatumWriter
import org.apache.avro.generic.GenericRecord
import org.apache.avro.io.EncoderFactory
import org.apache.kafka.clients.producer.ProducerRecord
import org.springframework.kafka.core.KafkaTemplate
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.time.Instant
import java.util.concurrent.TimeUnit

data class DltMessage(
    val orderId: String,
    val resultId: String,
    val topic: String,
    val payload: ByteArray,
    val reason: String,
    val failedAt: Instant,
    val attempt: Int,
)

/**
 * Publica o envelope da ADR order/0020 no tópico `<original>.dlt`.
 * `payloadOriginal` é o bytes recebido, sem reinterpretar.
 */
class KafkaDltPublisher(
    private val kafka: KafkaTemplate<String, ByteArray>,
) : DltPublisher {
    private val schema: Schema = Schema.Parser().parse(
        requireNotNull(javaClass.getResourceAsStream("/avro/dlt-envelope.avsc")) { "dlt-envelope.avsc" },
    )

    override fun publish(message: DltMessage) {
        val sent = runCatching {
            kafka.send(ProducerRecord(ResultTopics.dlt(message.topic), message.orderId, encode(message)))
                .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }
        sent.exceptionOrNull()?.let { throw it }
    }

    private fun encode(message: DltMessage): ByteArray {
        val record = GenericData.Record(schema)
        record.put("orderId", message.orderId)
        record.put("resultId", message.resultId)
        record.put("topicOriginal", message.topic)
        record.put("payloadOriginal", ByteBuffer.wrap(message.payload))
        record.put("failureReason", message.reason)
        record.put("failedAt", message.failedAt.toEpochMilli())
        record.put("attempt", message.attempt)
        return bytes(record)
    }

    private fun bytes(record: GenericRecord): ByteArray {
        val out = ByteArrayOutputStream()
        val encoder = EncoderFactory.get().binaryEncoder(out, null)
        GenericDatumWriter<GenericRecord>(schema).write(record, encoder)
        encoder.flush()
        return out.toByteArray()
    }

    private companion object {
        const val SEND_TIMEOUT_SECONDS = 10L
    }
}

interface DltPublisher {
    fun publish(message: DltMessage)
}
