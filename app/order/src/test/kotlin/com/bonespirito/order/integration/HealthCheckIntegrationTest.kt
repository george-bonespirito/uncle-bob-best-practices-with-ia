package com.bonespirito.order.integration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT
import org.springframework.boot.test.web.client.TestRestTemplate
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import java.util.Map

/**
 * O Actuator expõe `/actuator/health` e deve responder UP quando o banco
 * (PostgreSQL 18.7 embutido) está acessível. Só roda na `integrationTest`
 * (Postgres real), nunca no `check` (H2 in-memory).
 */
@Tag("integration")
@SpringBootTest(webEnvironment = RANDOM_PORT)
@Suppress("UNCHECKED_CAST")
class HealthCheckIntegrationTest {

    @LocalServerPort
    private var port = 0

    private val rest = TestRestTemplate()

    @Test
    fun `o actuator health reporta UP com o Postgres embutido`() {
        val response: ResponseEntity<Map<String, Any>> =
            rest.getForEntity("http://localhost:$port/actuator/health", Map::class.java)
                as ResponseEntity<Map<String, Any>>

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(response.body?.get("status")).isEqualTo("UP")
    }
}
