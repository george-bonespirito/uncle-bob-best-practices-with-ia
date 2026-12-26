package com.bonespirito.pricing

import com.bonespirito.pricing.infra.conductor.PricingWorkerLoop
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext

@SpringBootTest
class WorkerStaysOffTest {
    @Autowired
    private lateinit var context: ApplicationContext

    @Test
    fun `com a propriedade desligada o laco nao sobe`() {
        assertThat(context.getBeansOfType(PricingWorkerLoop::class.java)).isEmpty()
    }
}
