package com.bonespirito.order.infra.kafka

import com.bonespirito.order.application.StageProcessingResult
import com.bonespirito.order.application.port.OrderRepository
import com.bonespirito.order.application.port.OrderUpdateQueue
import com.bonespirito.order.application.port.UpdateEvent
import com.bonespirito.order.domain.Order
import com.bonespirito.order.domain.SourceOrderReference
import com.bonespirito.order.support.ResultMessages
import io.mockk.every
import io.mockk.mockk
import org.apache.avro.generic.GenericRecord
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.dao.TransientDataAccessResourceException
import org.springframework.kafka.support.Acknowledgment
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Os oito caminhos do [ResultConsumer] na task `test`, sem broker.
 * O relógio é fixo e a espera da retentativa é uma lista, não o tempo real.
 */
class ResultConsumerSemBrokerTest {
    private val orderId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
    private val resultId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
    private val failedAt = Instant.parse("2026-12-19T12:00:00Z")
    private val payload = byteArrayOf(1, 2, 3)

    @Test
    fun `gravado confirma o offset e nao publica no DLT`() {
        val world = world(enqueue = { true })

        world.consumer.onResult(record(), world.ack)

        assertThat(world.ack.count).isEqualTo(1)
        assertThat(world.published).isEmpty()
        assertThat(world.waits).isEmpty()
        assertThat(world.enqueued).singleElement().satisfies({ event ->
            assertThat(event.command.orderId).isEqualTo(orderId)
            assertThat(event.command.resultId).isEqualTo(resultId)
        })
    }

    @Test
    fun `resultId repetido confirma o offset e nao publica no DLT`() {
        val world = world(enqueue = { false })

        world.consumer.onResult(record(), world.ack)

        assertThat(world.ack.count).isEqualTo(1)
        assertThat(world.published).isEmpty()
        assertThat(world.waits).isEmpty()
        assertThat(world.enqueued).hasSize(1)
    }

    @Test
    fun `payload nulo vai ao DLT como deserializacao`() {
        val world = world()

        world.consumer.onResult(record(value = null), world.ack)

        assertThat(world.ack.count).isEqualTo(1)
        assertThat(world.enqueued).isEmpty()
        assertThat(world.waits).isEmpty()
        assertThat(world.published).singleElement().satisfies({ message ->
            assertThat(message.reason).isEqualTo("deserializacao")
            assertThat(message.reason).doesNotContain("nulo")
            assertThat(message.orderId).isEmpty()
            assertThat(message.resultId).isEmpty()
            assertThat(message.attempt).isEqualTo(1)
            assertThat(message.payload).isEmpty()
            assertThat(message.failedAt).isEqualTo(failedAt)
            assertThat(message.topic).isEqualTo(ResultTopics.CUSTOMER)
        })
    }

    @Test
    fun `erro do decoder vai ao DLT sem tentar de novo`() {
        val world = world(decode = { throw ResultDeserializationException("avro") })

        world.consumer.onResult(record(), world.ack)

        assertThat(world.ack.count).isEqualTo(1)
        assertThat(world.waits).isEmpty()
        assertThat(world.enqueued).isEmpty()
        assertThat(world.published).singleElement().satisfies({ message ->
            assertThat(message.reason).isEqualTo("deserializacao")
            assertThat(message.reason).doesNotContain("avro")
            assertThat(message.orderId).isEmpty()
            assertThat(message.resultId).isEmpty()
            assertThat(message.attempt).isEqualTo(1)
            assertThat(message.payload).isEqualTo(payload)
            assertThat(message.failedAt).isEqualTo(failedAt)
        })
    }

    @Test
    fun `order desconhecido vai ao DLT com o orderId do registro`() {
        val world = world(knownOrder = false)

        world.consumer.onResult(record(), world.ack)

        assertThat(world.ack.count).isEqualTo(1)
        assertThat(world.waits).isEmpty()
        assertThat(world.enqueued).isEmpty()
        assertThat(world.published).singleElement().satisfies({ message ->
            assertThat(message.reason).isEqualTo("orderId")
            assertThat(message.orderId).isEqualTo(orderId.toString())
            assertThat(message.resultId).isEqualTo(resultId.toString())
            assertThat(message.attempt).isEqualTo(1)
            assertThat(message.payload).isEqualTo(payload)
            assertThat(message.failedAt).isEqualTo(failedAt)
            assertThat(message.topic).isEqualTo(ResultTopics.CUSTOMER)
        })
    }

    @Test
    fun `falha transitoria na primeira tentativa grava na segunda`() {
        var calls = 0
        val world = world(enqueue = {
            calls += 1
            if (calls == 1) {
                throw TransientDataAccessResourceException("banco")
            }
            true
        })

        world.consumer.onResult(record(), world.ack)

        assertThat(world.ack.count).isEqualTo(1)
        assertThat(world.published).isEmpty()
        assertThat(world.waits).containsExactly(200L)
        assertThat(world.enqueued).hasSize(2)
        assertThat(world.enqueued.last().command.resultId).isEqualTo(resultId)
    }

    @Test
    fun `falha transitoria nas tres tentativas vai ao DLT`() {
        val world = world(enqueue = { throw TransientDataAccessResourceException("banco") })

        world.consumer.onResult(record(), world.ack)

        assertThat(world.ack.count).isEqualTo(1)
        assertThat(world.waits).containsExactly(200L, 500L, 1_000L)
        assertThat(world.enqueued).hasSize(3)
        assertThat(world.published).singleElement().satisfies({ message ->
            assertThat(message.attempt).isEqualTo(3)
            assertThat(message.orderId).isEmpty()
            assertThat(message.resultId).isEmpty()
            assertThat(message.reason).isEqualTo("TransientDataAccessResourceException")
            assertThat(message.reason).doesNotContain("banco")
            assertThat(message.payload).isEqualTo(payload)
            assertThat(message.failedAt).isEqualTo(failedAt)
        })
    }

    @Test
    fun `excecao fora da lista curta vai ao DLT na hora`() {
        val world = world(enqueue = { throw IllegalStateException("nunca-vista") })

        world.consumer.onResult(record(), world.ack)

        assertThat(world.ack.count).isEqualTo(1)
        assertThat(world.waits).isEmpty()
        assertThat(world.enqueued).hasSize(1)
        assertThat(world.published).singleElement().satisfies({ message ->
            assertThat(message.attempt).isEqualTo(1)
            assertThat(message.reason).isEqualTo("IllegalStateException")
            assertThat(message.reason).doesNotContain("nunca-vista")
            assertThat(message.orderId).isEqualTo(orderId.toString())
            assertThat(message.resultId).isEqualTo(resultId.toString())
            assertThat(message.payload).isEqualTo(payload)
            assertThat(message.failedAt).isEqualTo(failedAt)
        })
    }

    @Test
    fun `segunda leitura do registro falha e o DLT sai sem os ids`() {
        var reads = 0
        val world = world(
            enqueue = { throw IllegalStateException("nunca-vista") },
            decode = {
                reads += 1
                if (reads > 1) {
                    throw ResultDeserializationException("leitura")
                }
                ResultMessages.customerFailure(orderId, resultId, "CUSTOMER_NOT_FOUND")
            },
        )

        world.consumer.onResult(record(), world.ack)

        assertThat(world.ack.count).isEqualTo(1)
        assertThat(world.waits).isEmpty()
        assertThat(world.enqueued).hasSize(1)
        assertThat(reads).isEqualTo(2)
        assertThat(world.published).singleElement().satisfies({ message ->
            assertThat(message.attempt).isEqualTo(1)
            assertThat(message.reason).isEqualTo("IllegalStateException")
            assertThat(message.reason).doesNotContain("leitura")
            assertThat(message.orderId).isEmpty()
            assertThat(message.resultId).isEmpty()
            assertThat(message.payload).isEqualTo(payload)
            assertThat(message.failedAt).isEqualTo(failedAt)
        })
    }

    private fun record(value: ByteArray? = payload): ConsumerRecord<String, ByteArray> =
        ConsumerRecord(ResultTopics.CUSTOMER, 0, 0L, resultId.toString(), value)

    private fun world(
        knownOrder: Boolean = true,
        enqueue: () -> Boolean = { true },
        decode: () -> GenericRecord = {
            ResultMessages.customerFailure(orderId, resultId, "CUSTOMER_NOT_FOUND")
        },
    ): Harness {
        val published = mutableListOf<DltMessage>()
        val enqueued = mutableListOf<UpdateEvent>()
        val waits = mutableListOf<Long>()
        val order = Order(
            id = orderId,
            sourceOrderReference = SourceOrderReference("sys", "1"),
            customerId = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc"),
            orderCreatedAt = Instant.EPOCH,
        )
        val orders = mockk<OrderRepository>()
        every { orders.findById(any()) } returns if (knownOrder) order else null
        val queue = mockk<OrderUpdateQueue>()
        every { queue.enqueue(any()) } answers {
            enqueued.add(firstArg())
            enqueue()
        }
        val decoder = mockk<ResultDecoder>()
        every { decoder.decode(any(), any()) } answers { decode() }
        val dlt = mockk<DltPublisher>()
        every { dlt.publish(any()) } answers { published.add(firstArg()) }
        val consumer = ResultConsumer(
            decoder,
            ResultRecordMapper(),
            StageProcessingResult(orders, queue),
            dlt,
            ConsumerRetry { waits.add(it) },
            Clock.fixed(failedAt, ZoneOffset.UTC),
        )
        return Harness(consumer, CountingAck(), published, enqueued, waits)
    }

    private class CountingAck : Acknowledgment {
        var count: Int = 0
            private set

        override fun acknowledge() {
            count += 1
        }
    }

    private data class Harness(
        val consumer: ResultConsumer,
        val ack: CountingAck,
        val published: List<DltMessage>,
        val enqueued: List<UpdateEvent>,
        val waits: List<Long>,
    )
}
