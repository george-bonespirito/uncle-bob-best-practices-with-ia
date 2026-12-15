package com.bonespirito.order.infra.kafka

import com.bonespirito.order.application.port.OrderRepository
import com.bonespirito.order.domain.Order
import com.bonespirito.order.domain.OrderItem
import com.bonespirito.order.domain.OrderStatus.PROCESSING
import com.bonespirito.order.domain.SourceOrderReference
import com.bonespirito.order.support.ResultMessages
import org.apache.avro.Schema
import org.apache.avro.generic.GenericDatumReader
import org.apache.avro.generic.GenericRecord
import org.apache.avro.io.DecoderFactory
import org.apache.kafka.clients.admin.AdminClient
import org.apache.kafka.clients.admin.AdminClientConfig
import org.apache.kafka.clients.admin.OffsetSpec
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.StringSerializer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.kafka.config.KafkaListenerEndpointRegistry
import org.springframework.kafka.test.context.EmbeddedKafka
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS
import java.nio.ByteBuffer
import java.time.Duration
import java.time.Instant
import java.util.Properties
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport

@Tag("kafka")
@EmbeddedKafka(partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@SpringBootTest(
    properties = [
        "spring.kafka.listener.auto-startup=true",
        "order.update-pool.enabled=true",
        "order.kafka.registry=memory",
    ],
)
@DirtiesContext(classMode = AFTER_CLASS)
class ResultConsumerEmbeddedTest {
    @Autowired
    private lateinit var orders: OrderRepository

    @Autowired
    private lateinit var jdbc: JdbcTemplate

    @Autowired
    private lateinit var schemas: MemorySchemaSource

    @Autowired
    private lateinit var listeners: KafkaListenerEndpointRegistry

    @Value("\${spring.kafka.bootstrap-servers}")
    private lateinit var brokers: String

    private val dltSchema: Schema = Schema.Parser().parse(
        requireNotNull(javaClass.getResourceAsStream("/avro/dlt-envelope.avsc")),
    )

    @BeforeEach
    fun schemas() {
        schemas.reset()
        schemas.register(ResultMessages.CUSTOMER_ID, ResultMessages.customer)
        schemas.register(ResultMessages.PRODUCT_ID, ResultMessages.product)
        schemas.register(ResultMessages.PRICING_ID, ResultMessages.pricing)
        until { listeners.getListenerContainer("order-result")?.assignedPartitions?.isNotEmpty() == true }
    }

    @Test
    fun `os tres topicos gravam o json e o pool aplica sem o teste chamar o pool`() {
        val order = orders.save(pedido())
        val customerId = UUID.randomUUID()
        val productId = UUID.randomUUID()
        val pricingId = UUID.randomUUID()
        val address = UUID.randomUUID()
        send(
            ResultTopics.CUSTOMER,
            ResultMessages.CUSTOMER_ID,
            ResultMessages.customer(order.id, customerId, "Ada", address),
        )
        send(
            ResultTopics.PRODUCT,
            ResultMessages.PRODUCT_ID,
            ResultMessages.product(order.id, productId, "SKU-1", "Parafuso"),
        )
        send(
            ResultTopics.PRICING,
            ResultMessages.PRICING_ID,
            ResultMessages.pricing(order.id, pricingId, "SKU-1", "12.50"),
        )

        until {
            val saved = orders.findById(order.id)
            saved?.customerSnapshot?.legalName == "Ada" &&
                saved.items.first().productSnapshot?.name == "Parafuso" &&
                saved.items.first().unitPrice?.toPlainString() == "12.50"
        }
        assertThat(step(customerId)).isEqualTo("CUSTOMER")
        assertThat(payload(customerId)).contains("\"task\":\"CUSTOMER\"").contains("Ada")
        assertThat(step(productId)).isEqualTo("PRODUCT")
        assertThat(payload(productId)).contains("\"task\":\"PRODUCT\"")
        assertThat(step(pricingId)).isEqualTo("PRICING")
        assertThat(payload(pricingId)).contains("\"task\":\"PRICING\"")
        acked(ResultTopics.CUSTOMER)
        acked(ResultTopics.PRODUCT)
        acked(ResultTopics.PRICING)
    }

    @Test
    fun `o mesmo resultId duas vezes deixa uma linha`() {
        val order = orders.save(pedido())
        val resultId = UUID.randomUUID()
        val record = ResultMessages.customer(order.id, resultId, "Ada", UUID.randomUUID())
        send(ResultTopics.CUSTOMER, ResultMessages.CUSTOMER_ID, record)
        send(ResultTopics.CUSTOMER, ResultMessages.CUSTOMER_ID, record)

        until { schemas.lookups() >= 2 && rows(resultId) == 1 && orders.findById(order.id)?.customerSnapshot != null }
        assertThat(rows(resultId)).isEqualTo(1)
        acked(ResultTopics.CUSTOMER)
    }

    @Test
    fun `orderId inexistente vai ao DLT e nao grava linha`() {
        val orderId = UUID.randomUUID()
        val resultId = UUID.randomUUID()
        send(
            ResultTopics.CUSTOMER,
            ResultMessages.CUSTOMER_ID,
            ResultMessages.customer(orderId, resultId, "Ada", UUID.randomUUID()),
        )
        val envelope = readDlt(ResultTopics.CUSTOMER) { it.get("resultId").toString() == resultId.toString() }
        assertThat(envelope.get("orderId").toString()).isEqualTo(orderId.toString())
        assertThat(envelope.get("resultId").toString()).isEqualTo(resultId.toString())
        assertThat(envelope.get("topicOriginal").toString()).isEqualTo(ResultTopics.CUSTOMER)
        assertThat(envelope.get("failureReason").toString()).isEqualTo("orderId")
        assertThat(envelope.get("attempt")).isEqualTo(1)
        assertThat(envelope.get("failureReason").toString()).doesNotContain("Ada")
        assertThat(rows(resultId)).isEqualTo(0)
        acked(ResultTopics.CUSTOMER)
    }

    @Test
    fun `bytes ilegiveis vao ao DLT sem repetir o valor`() {
        val secret = "SegredoColchete"
        val bytes = "lixo-$secret".toByteArray()
        sendRaw(ResultTopics.PRODUCT, bytes)
        val envelope = readDlt(ResultTopics.PRODUCT) { bytesOf(it, "payloadOriginal").contentEquals(bytes) }
        assertThat(envelope.get("failureReason").toString()).isEqualTo("deserializacao")
        assertThat(envelope.get("failureReason").toString()).doesNotContain(secret)
        assertThat(envelope.get("attempt")).isEqualTo(1)
        assertThat(bytesOf(envelope, "payloadOriginal")).isEqualTo(bytes)
        assertThat(envelope.get("topicOriginal").toString()).isEqualTo(ResultTopics.PRODUCT)
        acked(ResultTopics.PRODUCT)
    }

    @Test
    fun `timeout do registro tenta tres vezes e vai ao DLT`() {
        schemas.failAlways { SchemaLookupTimeoutException(IllegalStateException("demorou")) }
        val order = orders.save(pedido())
        val resultId = UUID.randomUUID()
        send(
            ResultTopics.PRICING,
            ResultMessages.PRICING_ID,
            ResultMessages.pricing(order.id, resultId, "SKU-1", "12.50"),
        )
        val envelope = readDlt(ResultTopics.PRICING) { it.get("attempt") == 3 }
        assertThat(envelope.get("attempt")).isEqualTo(3)
        assertThat(envelope.get("failureReason").toString()).isEqualTo("SchemaLookupTimeoutException")
        assertThat(envelope.get("failureReason").toString()).doesNotContain("12.50")
        assertThat(schemas.lookups()).isEqualTo(3)
        assertThat(rows(resultId)).isEqualTo(0)
        acked(ResultTopics.PRICING)
    }

    @Test
    fun `excecao desconhecida vai ao DLT na hora`() {
        schemas.failAlways { IllegalStateException("nunca-vista-xyz") }
        val order = orders.save(pedido())
        val resultId = UUID.randomUUID()
        send(
            ResultTopics.CUSTOMER,
            ResultMessages.CUSTOMER_ID,
            ResultMessages.customer(order.id, resultId, "Ada", UUID.randomUUID()),
        )
        val envelope = readDlt(ResultTopics.CUSTOMER) {
            it.get("failureReason").toString() == "IllegalStateException"
        }
        assertThat(envelope.get("attempt")).isEqualTo(1)
        assertThat(envelope.get("failureReason").toString()).isEqualTo("IllegalStateException")
        assertThat(envelope.get("failureReason").toString()).doesNotContain("nunca-vista-xyz")
        assertThat(rows(resultId)).isEqualTo(0)
        acked(ResultTopics.CUSTOMER)
    }

    private fun send(topic: String, schemaId: Long, record: GenericRecord) {
        sendRaw(topic, ResultMessages.encode(schemaId, record))
    }

    private fun sendRaw(topic: String, bytes: ByteArray) {
        producer().use { it.send(ProducerRecord(topic, bytes)).get(10, TimeUnit.SECONDS) }
    }

    private fun readDlt(topic: String, matches: (GenericRecord) -> Boolean): GenericRecord {
        consumer("dlt-${UUID.randomUUID()}", ResultTopics.dlt(topic)).use { reader ->
            val deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos()
            while (System.nanoTime() < deadline) {
                val batch = reader.poll(Duration.ofMillis(200))
                val found = batch.map { readEnvelope(it.value()) }.firstOrNull(matches)
                if (found != null) {
                    return found
                }
            }
        }
        error("DLT sem a mensagem em ${ResultTopics.dlt(topic)}")
    }

    private fun readEnvelope(bytes: ByteArray): GenericRecord =
        GenericDatumReader<GenericRecord>(dltSchema).read(null, DecoderFactory.get().binaryDecoder(bytes, null))

    private fun bytesOf(record: GenericRecord, field: String): ByteArray {
        val buffer = record.get(field) as ByteBuffer
        val copy = ByteArray(buffer.remaining())
        buffer.duplicate().get(copy)
        return copy
    }

    private fun acked(topic: String) {
        until {
            val committed = committed(topic)
            val end = end(topic)
            committed != null && end != null && committed >= end && end > 0
        }
    }

    private fun committed(topic: String): Long? {
        admin().use { client ->
            val offsets = client.listConsumerGroupOffsets(ResultTopics.GROUP)
                .partitionsToOffsetAndMetadata()
                .get(5, TimeUnit.SECONDS)
            return offsets[TopicPartition(topic, 0)]?.offset()
        }
    }

    private fun end(topic: String): Long? {
        admin().use { client ->
            val tp = TopicPartition(topic, 0)
            val listed = client.listOffsets(mapOf(tp to OffsetSpec.latest())).partitionResult(tp)
            return listed.get(5, TimeUnit.SECONDS).offset()
        }
    }

    private fun rows(resultId: UUID): Int {
        val total = jdbc.queryForObject(
            "select count(*) from order_update_event where result_id = ?",
            Integer::class.java,
            resultId,
        )
        return total?.toInt() ?: 0
    }

    private fun step(resultId: UUID): String = jdbc.queryForObject(
        "select step_type from order_update_event where result_id = ?",
        String::class.java,
        resultId,
    )!!

    private fun payload(resultId: UUID): String = jdbc.queryForObject(
        "select payload from order_update_event where result_id = ?",
        String::class.java,
        resultId,
    )!!

    private fun pedido(): Order = Order(
        sourceOrderReference = SourceOrderReference("SAP", "DE5-${UUID.randomUUID()}"),
        customerId = UUID.randomUUID(),
        orderCreatedAt = Instant.parse("2026-12-11T00:00:00Z"),
        status = PROCESSING,
    ).also { order ->
        order.items.add(OrderItem(order = order, sku = "SKU-1", quantity = 1))
    }

    private fun until(condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos()
        while (!condition()) {
            check(System.nanoTime() < deadline) { "tempo esgotado" }
            LockSupport.parkNanos(20_000_000)
        }
    }

    private fun producer(): KafkaProducer<String, ByteArray> {
        val props = Properties()
        props[ProducerConfig.BOOTSTRAP_SERVERS_CONFIG] = brokers
        props[ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG] = StringSerializer::class.java.name
        props[ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG] = ByteArraySerializer::class.java.name
        return KafkaProducer(props)
    }

    private fun consumer(group: String, topic: String): KafkaConsumer<String, ByteArray> {
        val props = Properties()
        props[ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG] = brokers
        props[ConsumerConfig.GROUP_ID_CONFIG] = group
        props[ConsumerConfig.AUTO_OFFSET_RESET_CONFIG] = "earliest"
        props[ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG] = StringDeserializer::class.java.name
        props[ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG] = ByteArrayDeserializer::class.java.name
        return KafkaConsumer<String, ByteArray>(props).also { it.subscribe(listOf(topic)) }
    }

    private fun admin(): AdminClient =
        AdminClient.create(mapOf(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG to brokers))
}
