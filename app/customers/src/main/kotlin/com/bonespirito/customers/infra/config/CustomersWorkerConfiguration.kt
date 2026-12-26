package com.bonespirito.customers.infra.config

import com.bonespirito.customers.application.CustomerCatalog
import com.bonespirito.customers.application.CustomerEnrichmentWorker
import com.bonespirito.customers.application.ResultIds
import com.bonespirito.customers.infra.avro.CustomerResultCodec
import com.bonespirito.customers.infra.conductor.CustomerWorkerLoop
import com.bonespirito.customers.infra.conductor.HttpConductorClient
import com.bonespirito.customers.infra.kafka.KafkaResultPublisher
import com.bonespirito.customers.infra.registry.HttpSchemaCatalog
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.apache.kafka.common.serialization.StringSerializer
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration
import java.util.Properties

@ConfigurationProperties(prefix = "customers")
data class CustomersSettings(
    val conductor: Conductor = Conductor(),
    val kafka: Kafka = Kafka(),
    val registry: Registry = Registry(),
) {
    data class Conductor(val baseUrl: String = "http://127.0.0.1:8080/api")
    data class Kafka(val bootstrap: String = "localhost:9092")
    data class Registry(val baseUrl: String = "http://127.0.0.1:8081/apis/registry/v2")
}

@Configuration
@EnableConfigurationProperties(CustomersSettings::class)
@ConditionalOnProperty(prefix = "customers.worker", name = ["enabled"], havingValue = "true")
class CustomersWorkerConfiguration(
    private val settings: CustomersSettings,
    private val catalog: CustomerCatalog,
) {
    @Bean(destroyMethod = "close")
    fun customerKafkaProducer(): KafkaProducer<String, ByteArray> =
        BoundedKafkaProducer(kafkaProducerProperties(settings.kafka.bootstrap))

    @Bean
    fun schemaCatalog(): HttpSchemaCatalog = HttpSchemaCatalog(settings.registry.baseUrl)

    @Bean
    fun resultPublisher(
        customerKafkaProducer: KafkaProducer<String, ByteArray>,
        schemaCatalog: HttpSchemaCatalog,
    ): KafkaResultPublisher = KafkaResultPublisher(customerKafkaProducer, CustomerResultCodec(schemaCatalog))

    @Bean
    fun conductorTasks(): HttpConductorClient = HttpConductorClient(settings.conductor.baseUrl)

    @Bean
    fun customerEnrichmentWorker(
        conductorTasks: HttpConductorClient,
        resultPublisher: KafkaResultPublisher,
    ): CustomerEnrichmentWorker = CustomerEnrichmentWorker(
        conductor = conductorTasks,
        catalog = catalog,
        publisher = resultPublisher,
        ids = ResultIds(),
    )

    @Bean
    fun customerWorkerLoop(customerEnrichmentWorker: CustomerEnrichmentWorker): CustomerWorkerLoop =
        CustomerWorkerLoop(customerEnrichmentWorker)
}

/**
 * Tetos do pior caso. O padrão do cliente (max.block 60 s, delivery 120 s) não cabe no grace.
 * O Kafka exige delivery.timeout.ms >= linger.ms + request.timeout.ms.
 */
internal fun kafkaProducerProperties(bootstrap: String): Properties {
    val props = Properties()
    props[ProducerConfig.BOOTSTRAP_SERVERS_CONFIG] = bootstrap
    props[ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG] = StringSerializer::class.java.name
    props[ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG] = ByteArraySerializer::class.java.name
    props[ProducerConfig.ACKS_CONFIG] = "all"
    props[ProducerConfig.MAX_BLOCK_MS_CONFIG] = MAX_BLOCK_MS
    props[ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG] = DELIVERY_TIMEOUT_MS
    props[ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG] = REQUEST_TIMEOUT_MS
    props[ProducerConfig.LINGER_MS_CONFIG] = LINGER_MS
    return props
}

private const val MAX_BLOCK_MS = 5_000
private const val DELIVERY_TIMEOUT_MS = 10_000
private const val REQUEST_TIMEOUT_MS = 10_000
private const val LINGER_MS = 0

/**
 * O `close()` sem argumento do cliente 3.7.1 espera `Long.MAX_VALUE`.
 * Dez segundos cabem no que sobra do grace depois dos 40 s do `stop()`.
 */
internal open class BoundedKafkaProducer(props: Properties) : KafkaProducer<String, ByteArray>(props) {
    override fun close() {
        close(CLOSE_TIMEOUT)
    }

    companion object {
        val CLOSE_TIMEOUT: Duration = Duration.ofSeconds(10)
    }
}
