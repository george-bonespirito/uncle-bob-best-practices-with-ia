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
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.kafka.config.KafkaListenerEndpointRegistry
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.test.context.EmbeddedKafka
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS
import java.nio.ByteBuffer
import java.time.Duration
import java.time.Instant
import java.util.Properties
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

/** DLT que cai e volta. O consumer não pode confirmar o offset enquanto ele lança. */
class FlakyDlt(private val real: DltPublisher) : DltPublisher {
    val failing = AtomicBoolean(false)
    val calls = AtomicInteger()

    override fun publish(message: DltMessage) {
        calls.incrementAndGet()
        if (failing.get()) {
            error("dlt fora do ar")
        }
        real.publish(message)
    }
}

@TestConfiguration(proxyBeanMethods = false)
class FlakyDltConfig {
    @Bean
    @Primary
    fun flakyDlt(kafka: KafkaTemplate<String, ByteArray>): FlakyDlt = FlakyDlt(KafkaDltPublisher(kafka))
}

@Tag("kafka")
@EmbeddedKafka(partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@SpringBootTest(
    properties = [
        "spring.kafka.listener.auto-startup=true",
        "order.update-pool.enabled=true",
        "order.kafka.registry=memory",
    ],
)
@Import(FlakyDltConfig::class)
@DirtiesContext(classMode = AFTER_CLASS)
class ResultConsumerLostOffsetTest {
    @Autowired private lateinit var orders: OrderRepository
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var schemas: MemorySchemaSource
    @Autowired private lateinit var listeners: KafkaListenerEndpointRegistry
    @Autowired private lateinit var dlt: FlakyDlt

    @Value("\${spring.kafka.bootstrap-servers}")
    private lateinit var brokers: String

    private val dltSchema: Schema = Schema.Parser().parse(
        requireNotNull(javaClass.getResourceAsStream("/avro/dlt-envelope.avsc")),
    )

    @BeforeEach
    fun schemas() {
        schemas.reset()
        dlt.failing.set(false)
        dlt.calls.set(0)
        schemas.register(ResultMessages.CUSTOMER_ID, ResultMessages.customer)
        schemas.register(ResultMessages.PRODUCT_ID, ResultMessages.product)
        schemas.register(ResultMessages.PRICING_ID, ResultMessages.pricing)
        until({ "listener order-result sem partição" }) {
            listeners.getListenerContainer("order-result")?.assignedPartitions?.isNotEmpty() == true
        }
    }

    @Test
    fun `DLT fora do ar nao perde a mensagem e publica quando volta`() {
        dlt.failing.set(true)
        val antes = dlt.calls.get()
        val perdido = UUID.randomUUID()
        send(
            ResultTopics.CUSTOMER,
            ResultMessages.customer(UUID.randomUUID(), perdido, "Ada", UUID.randomUUID()),
            ResultMessages.CUSTOMER_ID,
        )
        until({ "DLT não foi chamado nesta tentativa (calls=${dlt.calls.get()}, antes=$antes)" }) {
            dlt.calls.get() > antes
        }
        dlt.failing.set(false)

        val envelope = readDlt(ResultTopics.CUSTOMER) {
            it.get("resultId").toString() == perdido.toString()
        }
        assertThat(envelope.get("failureReason").toString()).isEqualTo("orderId")
        assertThat(envelope.get("attempt")).isEqualTo(1)
        assertThat(rows(perdido)).isEqualTo(0)

        val order = orders.save(pedido())
        val seguinte = UUID.randomUUID()
        send(
            ResultTopics.CUSTOMER,
            ResultMessages.customer(order.id, seguinte, "Bea", UUID.randomUUID()),
            ResultMessages.CUSTOMER_ID,
        )
        until({
            val nome = orders.findById(order.id)?.customerSnapshot?.legalName
            "resultado $seguinte não aplicado (linhas=${rows(seguinte)}, legalName=$nome)"
        }) {
            rows(seguinte) == 1 && orders.findById(order.id)?.customerSnapshot?.legalName == "Bea"
        }
        acked(ResultTopics.CUSTOMER)
    }

    @Test
    fun `valor nulo vai ao DLT como deserializacao e o seguinte grava`() {
        sendRaw(ResultTopics.PRICING, null)
        val envelope = readDlt(ResultTopics.PRICING) {
            it.get("failureReason").toString() == "deserializacao"
        }
        assertThat(envelope.get("failureReason").toString()).isEqualTo("deserializacao")
        assertThat(envelope.get("orderId").toString()).isEmpty()
        assertThat(envelope.get("resultId").toString()).isEmpty()
        assertThat(envelope.get("attempt")).isEqualTo(1)
        assertThat(bytesOf(envelope, "payloadOriginal")).isEmpty()

        val order = orders.save(pedido())
        val seguinte = UUID.randomUUID()
        send(
            ResultTopics.PRICING,
            ResultMessages.pricing(order.id, seguinte, "SKU-1", "9.90"),
            ResultMessages.PRICING_ID,
        )
        until({
            val preco = orders.findById(order.id)?.items?.firstOrNull()?.unitPrice?.toPlainString()
            "preço de $seguinte não aplicado (linhas=${rows(seguinte)}, unitPrice=$preco)"
        }) {
            val saved = orders.findById(order.id)
            rows(seguinte) == 1 && saved?.items?.first()?.unitPrice?.toPlainString() == "9.90"
        }
        acked(ResultTopics.PRICING)
    }

    private fun send(topic: String, record: GenericRecord, schemaId: Long) {
        sendRaw(topic, ResultMessages.encode(schemaId, record))
    }

    private fun sendRaw(topic: String, bytes: ByteArray?) {
        producer().use { sender ->
            sender.send(ProducerRecord<String, ByteArray?>(topic, bytes)).get(10, TimeUnit.SECONDS)
        }
    }

    private fun readDlt(topic: String, matches: (GenericRecord) -> Boolean): GenericRecord {
        consumer("dlt-${UUID.randomUUID()}", ResultTopics.dlt(topic)).use { reader ->
            val deadline = System.nanoTime() + PRAZO.toNanos()
            while (System.nanoTime() < deadline) {
                val found = reader.poll(Duration.ofMillis(200))
                    .map { readEnvelope(it.value()) }
                    .firstOrNull(matches)
                if (found != null) {
                    return found
                }
            }
        }
        error("DLT sem a mensagem em ${ResultTopics.dlt(topic)}")
    }

    private fun readEnvelope(bytes: ByteArray): GenericRecord =
        GenericDatumReader<GenericRecord>(dltSchema).read(
            null,
            DecoderFactory.get().binaryDecoder(bytes, null),
        )

    private fun bytesOf(record: GenericRecord, field: String): ByteArray {
        val buffer = record.get(field) as ByteBuffer
        val copy = ByteArray(buffer.remaining())
        buffer.duplicate().get(copy)
        return copy
    }

    private fun acked(topic: String) {
        val tp = TopicPartition(topic, 0)
        admin().use { client ->
            until({
                val committed = committed(client, tp)
                val end = end(client, tp)
                "offset de $topic atrás do fim (committed=$committed, fim=$end)"
            }) {
                val committed = committed(client, tp)
                val end = end(client, tp)
                committed != null && end != null && committed >= end && end > 0
            }
        }
    }

    private fun committed(client: AdminClient, tp: TopicPartition): Long? =
        client.listConsumerGroupOffsets(ResultTopics.GROUP)
            .partitionsToOffsetAndMetadata()
            .get(5, TimeUnit.SECONDS)[tp]
            ?.offset()

    private fun end(client: AdminClient, tp: TopicPartition): Long? =
        client.listOffsets(mapOf(tp to OffsetSpec.latest()))
            .partitionResult(tp)
            .get(5, TimeUnit.SECONDS)
            .offset()

    private fun rows(resultId: UUID): Int = jdbc.queryForObject(
        "select count(*) from order_update_event where result_id = ?",
        Integer::class.java,
        resultId,
    )?.toInt() ?: 0

    private fun pedido(): Order = Order(
        sourceOrderReference = SourceOrderReference("SAP", "B1-${UUID.randomUUID()}"),
        customerId = UUID.randomUUID(),
        orderCreatedAt = Instant.parse("2026-12-11T00:00:00Z"),
        status = PROCESSING,
    ).also { order -> order.items.add(OrderItem(order = order, sku = "SKU-1", quantity = 1)) }

    /**
     * O prazo de 30 s continua. O que estourava na esteira era a espera abrir
     * um AdminClient a cada 20 ms e o contador do DLT valer para o teste anterior.
     * A mensagem nomeia a condição: o log da esteira só mostrava esta linha.
     */
    private fun until(detail: () -> String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + PRAZO.toNanos()
        while (!condition()) {
            check(System.nanoTime() < deadline) { "tempo esgotado: ${detail()}" }
            LockSupport.parkNanos(PAUSE_NS)
        }
    }

    private companion object {
        val PRAZO: Duration = Duration.ofSeconds(30)
        const val PAUSE_NS = 50_000_000L
    }

    private fun producer(): KafkaProducer<String, ByteArray?> {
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
