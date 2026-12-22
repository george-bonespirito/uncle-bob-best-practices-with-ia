package com.bonespirito.products.infra.kafka

import com.bonespirito.products.application.ProductSnapshotLine
import com.bonespirito.products.application.PublishedResult
import com.bonespirito.products.application.ResultKey
import com.bonespirito.products.infra.avro.AvroWire
import com.bonespirito.products.infra.avro.ProductResultCodec
import com.bonespirito.products.infra.registry.SchemaCatalog
import org.apache.avro.Schema
import org.apache.avro.generic.GenericRecord
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.StringSerializer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.kafka.test.EmbeddedKafkaBroker
import org.springframework.kafka.test.context.EmbeddedKafka
import java.time.Duration
import java.time.Instant
import java.util.Properties
import java.util.UUID

@Tag("kafka")
@EmbeddedKafka(partitions = 1, topics = [KafkaResultPublisher.TOPIC])
@SpringBootTest
class KafkaResultPublisherTest {
    @Autowired
    private lateinit var broker: EmbeddedKafkaBroker

    @Test
    fun `o kafka embutido recebe o prefixo e o status do sku`() {
        val codec = ProductResultCodec(SchemaCatalog { SCHEMA_ID })
        val producer = KafkaProducer<String, ByteArray>(producerProps(broker.brokersAsString))
        try {
            KafkaResultPublisher(producer, codec).publish(success())
            val record = read(broker.brokersAsString)
            assertThat(record.key()).isEqualTo("22222222-2222-2222-2222-222222222222")
            assertThat(record.key()).isNotEqualTo("11111111-1111-1111-1111-111111111111")
            val bytes = record.value()
            assertThat(bytes[0]).isEqualTo(AvroWire.MAGIC)
            assertThat(AvroWire.globalId(bytes)).isEqualTo(SCHEMA_ID)
            val schema = Schema.Parser().parse(codec.schemaText())
            val payload = AvroWire.decode(schema, bytes).get("payload") as GenericRecord
            val line = (payload.get("productSnapshots") as List<*>).single() as GenericRecord
            assertThat(line.get("sku").toString()).isEqualTo("FUR-1")
            assertThat(line.get("status").toString()).isEqualTo("INACTIVE")
        } finally {
            producer.close()
        }
    }

    private fun success() = PublishedResult.Success(
        key = ResultKey(
            orderId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
            resultId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
            workflowTaskId = "task-9",
            attempt = 1,
            occurredAt = Instant.parse("2026-12-15T12:00:00Z"),
        ),
        lines = listOf(ProductSnapshotLine("FUR-1", "Furadeira", "Ferramentas", "INACTIVE")),
    )

    private fun read(brokers: String): ConsumerRecord<String, ByteArray> {
        val consumer = KafkaConsumer<String, ByteArray>(consumerProps(brokers))
        consumer.subscribe(listOf(KafkaResultPublisher.TOPIC))
        val deadline = System.nanoTime() + Duration.ofSeconds(WAIT_SECONDS).toNanos()
        try {
            while (System.nanoTime() < deadline) {
                val records = consumer.poll(Duration.ofMillis(POLL_MS))
                if (!records.isEmpty) {
                    return records.iterator().next()
                }
            }
        } finally {
            consumer.close()
        }
        error("nenhuma mensagem em ${KafkaResultPublisher.TOPIC}")
    }

    private fun producerProps(brokers: String): Properties = Properties().also {
        it[ProducerConfig.BOOTSTRAP_SERVERS_CONFIG] = brokers
        it[ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG] = StringSerializer::class.java.name
        it[ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG] = ByteArraySerializer::class.java.name
    }

    private fun consumerProps(brokers: String): Properties = Properties().also {
        it[ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG] = brokers
        it[ConsumerConfig.GROUP_ID_CONFIG] = "products-publisher-test"
        it[ConsumerConfig.AUTO_OFFSET_RESET_CONFIG] = "earliest"
        it[ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG] = StringDeserializer::class.java.name
        it[ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG] = ByteArrayDeserializer::class.java.name
    }

    companion object {
        private const val SCHEMA_ID = 4L
        private const val WAIT_SECONDS = 20L
        private const val POLL_MS = 200L
    }
}
