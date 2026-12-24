package com.bonespirito.pricing.infra.config

import com.bonespirito.pricing.application.PriceCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PricingWorkerConfigurationTest {
    @Test
    fun `monta o produtor e o worker sem subir o laco`() {
        val config = PricingWorkerConfiguration(
            PricingSettings(),
            PriceCatalog { null },
        )
        val producer = config.pricingKafkaProducer()
        try {
            val publisher = config.resultPublisher(producer, config.schemaCatalog())
            val worker = config.pricingEnrichmentWorker(config.conductorTasks(), publisher)
            assertThat(config.pricingWorkerLoop(worker).isRunning).isFalse()
        } finally {
            producer.close()
        }
    }
}
