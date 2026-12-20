package com.bonespirito.customers.infra.config

import com.bonespirito.customers.application.CustomerCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CustomersWorkerConfigurationTest {
    @Test
    fun `monta o produtor e o worker sem subir o laco`() {
        val config = CustomersWorkerConfiguration(
            CustomersSettings(),
            CustomerCatalog { null },
        )
        val producer = config.customerKafkaProducer()
        try {
            val publisher = config.resultPublisher(producer, config.schemaCatalog())
            val worker = config.customerEnrichmentWorker(config.conductorTasks(), publisher)
            assertThat(config.customerWorkerLoop(worker).isRunning).isFalse()
        } finally {
            producer.close()
        }
    }
}
