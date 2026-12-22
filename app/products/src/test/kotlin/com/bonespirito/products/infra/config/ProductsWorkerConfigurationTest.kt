package com.bonespirito.products.infra.config

import com.bonespirito.products.application.ProductCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ProductsWorkerConfigurationTest {
    @Test
    fun `monta o produtor e o worker sem subir o laco`() {
        val config = ProductsWorkerConfiguration(
            ProductsSettings(),
            ProductCatalog { null },
        )
        val producer = config.productKafkaProducer()
        try {
            val publisher = config.resultPublisher(producer, config.schemaCatalog())
            val worker = config.productEnrichmentWorker(config.conductorTasks(), publisher)
            assertThat(config.productWorkerLoop(worker).isRunning).isFalse()
        } finally {
            producer.close()
        }
    }
}
