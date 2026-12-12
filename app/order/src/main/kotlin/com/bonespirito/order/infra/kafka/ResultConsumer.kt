package com.bonespirito.order.infra.kafka

import com.bonespirito.order.application.StageDecision
import com.bonespirito.order.application.StageProcessingResult
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.kafka.support.Acknowledgment
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * Confirma o offset só depois da linha gravada, ou depois do DLT quando
 * a linha não é gravada. As três tasks compartilham um consumer group.
 */
@Component
class ResultConsumer(
    private val decoder: ResultDecoder,
    private val mapper: ResultRecordMapper,
    private val stage: StageProcessingResult,
    private val dlt: DltPublisher,
    private val retry: ConsumerRetry,
    private val clock: Clock = Clock.systemUTC(),
) {
    @KafkaListener(
        id = "order-result",
        topics = [ResultTopics.CUSTOMER, ResultTopics.PRODUCT, ResultTopics.PRICING],
        groupId = ResultTopics.GROUP,
        containerFactory = "resultListenerFactory",
    )
    fun onResult(record: ConsumerRecord<String, ByteArray>, ack: Acknowledgment) {
        val outcome = retry.run { accept(record) }
        if (outcome is RetryOutcome.GiveUp) {
            dlt.publish(envelope(record, outcome))
        }
        ack.acknowledge()
    }

    private fun accept(record: ConsumerRecord<String, ByteArray>) {
        val payload = record.value() ?: throw ResultDeserializationException("nulo")
        val event = mapper.toEvent(record.topic(), decoder.decode(record.topic(), payload))
        if (stage.stage(event) == StageDecision.UnknownOrder) {
            throw UnknownOrderForResult(event.command.orderId)
        }
    }

    private fun envelope(record: ConsumerRecord<String, ByteArray>, outcome: RetryOutcome.GiveUp): DltMessage {
        val ids = identifiers(record, outcome.error)
        return DltMessage(
            orderId = ids.first,
            resultId = ids.second,
            topic = record.topic(),
            payload = record.value() ?: ByteArray(0),
            reason = dltReason(outcome.error),
            failedAt = clock.instant(),
            attempt = outcome.attempt,
        )
    }

    private fun identifiers(record: ConsumerRecord<String, ByteArray>, error: Throwable): Pair<String, String> {
        val decoded = if (ConsumerRetry.isTransient(error) || deserialization(error)) {
            null
        } else {
            runCatching { decoder.decode(record.topic(), record.value()) }.getOrNull()
        }
        return decoded?.get("orderId")?.toString().orEmpty() to decoded?.get("resultId")?.toString().orEmpty()
    }
}
