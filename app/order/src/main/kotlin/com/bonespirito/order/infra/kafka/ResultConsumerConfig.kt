package com.bonespirito.order.infra.kafka

import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.apache.kafka.common.serialization.StringSerializer
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.autoconfigure.kafka.KafkaProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.core.DefaultKafkaProducerFactory
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.core.ProducerFactory
import org.springframework.kafka.listener.ContainerProperties
import org.springframework.kafka.listener.DefaultErrorHandler
import org.springframework.util.backoff.FixedBackOff
import java.time.Clock

@Configuration
class ResultConsumerConfig {
    @Bean
    fun resultListenerFactory(
        consumerFactory: ConsumerFactory<String, ByteArray>,
        properties: KafkaProperties,
    ): ConcurrentKafkaListenerContainerFactory<String, ByteArray> {
        val factory = ConcurrentKafkaListenerContainerFactory<String, ByteArray>()
        factory.consumerFactory = consumerFactory
        factory.containerProperties.ackMode = ContainerProperties.AckMode.MANUAL_IMMEDIATE
        factory.setAutoStartup(properties.listener.isAutoStartup)
        // 0 tentativas dava a mensagem por recuperada: o ack seguinte
        // confirmava o offset por cima, sem linha e sem DLT. Repetir
        // não duplica linha: a chave é o resultId.
        val errors = DefaultErrorHandler(
            FixedBackOff(DELIVERY_RETRY_MS, FixedBackOff.UNLIMITED_ATTEMPTS),
        )
        errors.setCommitRecovered(false)
        errors.setAckAfterHandle(false)
        factory.setCommonErrorHandler(errors)
        return factory
    }

    @Bean
    fun resultProducerFactory(properties: KafkaProperties): ProducerFactory<String, ByteArray> {
        val props = HashMap<String, Any>()
        props[ProducerConfig.BOOTSTRAP_SERVERS_CONFIG] = properties.bootstrapServers
        props[ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG] = StringSerializer::class.java
        props[ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG] = ByteArraySerializer::class.java
        return DefaultKafkaProducerFactory(props)
    }

    @Bean
    fun resultKafkaTemplate(factory: ProducerFactory<String, ByteArray>): KafkaTemplate<String, ByteArray> =
        KafkaTemplate(factory)

    @Bean
    fun consumerRetry(): ConsumerRetry = ConsumerRetry()

    @Bean
    fun resultClock(): Clock = Clock.systemUTC()

    @Bean
    @ConditionalOnProperty(prefix = "order.kafka", name = ["registry"], havingValue = "memory")
    fun memorySchemaSource(): MemorySchemaSource = MemorySchemaSource()

    @Bean
    @ConditionalOnProperty(prefix = "order.kafka", name = ["registry"], havingValue = "apicurio", matchIfMissing = true)
    fun apicurioSchemaSource(@Value("\${order.kafka.registry-url}") url: String): SchemaSource =
        ApicurioSchemaSource(url)

    @Bean
    fun resultDecoder(schemas: SchemaSource): ResultDecoder = RegistryResultDecoder(schemas)

    @Bean
    fun resultRecordMapper(): ResultRecordMapper = ResultRecordMapper()

    @Bean
    fun dltPublisher(kafka: KafkaTemplate<String, ByteArray>): DltPublisher = KafkaDltPublisher(kafka)

    private companion object {
        const val DELIVERY_RETRY_MS = 1_000L
    }
}
