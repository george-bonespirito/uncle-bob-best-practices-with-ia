package com.bonespirito.customers.infra.config

import com.bonespirito.customers.infra.conductor.HttpConductorClient
import com.bonespirito.customers.infra.registry.HttpSchemaCatalog
import com.zaxxer.hikari.HikariDataSource
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import java.nio.file.Path
import java.time.Duration
import java.util.Properties
import javax.sql.DataSource

@SpringBootTest
class WorkerCeilingTest {
    @Autowired
    private lateinit var dataSource: DataSource

    @Test
    fun `o pool e o producer nao voltam ao teto padrao`() {
        val hikari = dataSource.unwrap(HikariDataSource::class.java)
        assertThat(hikari.hikariConfigMXBean.connectionTimeout).isEqualTo(5_000L)
        assertThat(Path.of("src/main/resources/application.yml")).content().contains("connection-timeout: 5000")

        val props = kafkaProducerProperties("127.0.0.1:1")
        val maxBlock = props[ProducerConfig.MAX_BLOCK_MS_CONFIG] as Int
        val delivery = props[ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG] as Int
        val request = props[ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG] as Int
        val linger = props[ProducerConfig.LINGER_MS_CONFIG] as Int
        assertThat(maxBlock).isEqualTo(5_000)
        assertThat(maxBlock).isLessThan(60_000)
        assertThat(delivery).isLessThanOrEqualTo(10_000)
        assertThat(delivery).isLessThan(120_000)
        assertThat(request).isLessThan(30_000)
        assertThat(delivery).isGreaterThanOrEqualTo(linger + request)

        val producer = KafkaProducer<String, ByteArray>(props)
        try {
            val config = producerConfig(producer)
            assertThat(ceiling(config, ProducerConfig.MAX_BLOCK_MS_CONFIG)).isEqualTo(5_000L)
            assertThat(ceiling(config, ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG)).isLessThanOrEqualTo(10_000L)
            assertThat(ceiling(config, ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG)).isLessThan(30_000L)
        } finally {
            producer.close(Duration.ofSeconds(1))
        }
    }

    @Test
    fun `o close do producer cabe nos dez segundos que sobram do grace`() {
        assertThat(BoundedKafkaProducer.CLOSE_TIMEOUT).isEqualTo(Duration.ofSeconds(10))
        val probe = CloseProbe(kafkaProducerProperties("127.0.0.1:1"))
        probe.close()
        assertThat(probe.passed).isEqualTo(Duration.ofSeconds(10))
    }

    @Test
    fun `o http de producao continua em dois segundos`() {
        assertThat(HttpConductorClient.CONNECT).isEqualTo(Duration.ofSeconds(2))
        assertThat(HttpConductorClient.READ).isEqualTo(Duration.ofSeconds(2))
        assertThat(HttpSchemaCatalog.CONNECT).isEqualTo(Duration.ofSeconds(2))
        assertThat(HttpSchemaCatalog.READ).isEqualTo(Duration.ofSeconds(2))
    }

    private fun producerConfig(producer: KafkaProducer<*, *>): ProducerConfig {
        val field = generateSequence<Class<*>>(producer.javaClass) { it.superclass }
            .flatMap { it.declaredFields.asSequence() }
            .first { it.type == ProducerConfig::class.java }
        field.isAccessible = true
        return field.get(producer) as ProducerConfig
    }

    private fun ceiling(config: ProducerConfig, key: String): Long =
        (config.values()[key] as Number).toLong()
}

/**
 * O `close()` sem argumento do cliente 3.7.1 chama `close(Duration)` com
 * `Long.MAX_VALUE`. Esta sonda grava o prazo que o nosso `close()` passa.
 * Sem relógio: um `super.close()` cairia em `Long.MAX_VALUE` e o teste falha.
 */
private class CloseProbe(props: Properties) : BoundedKafkaProducer(props) {
    var passed: Duration? = null

    override fun close(timeout: Duration) {
        passed = timeout
        super.close(Duration.ZERO)
    }
}
