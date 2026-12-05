package com.bonespirito.order.integration

import com.bonespirito.order.domain.ImportBatchStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT
import org.springframework.boot.test.web.client.TestRestTemplate
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.core.io.ClassPathResource
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.util.LinkedMultiValueMap
import java.security.MessageDigest
import java.util.Map
import java.util.UUID

/**
 * Prova a V5 real (H2 com Flyway, task `test`, dentro do `check`):
 * - depois de um lote FAILED, reenviar o mesmo arquivo dá 202 com importBatchId novo,
 *   e o lote FAILED mantém status e completed_at;
 * - com lote PENDING, PROCESSING, COMPLETED ou COMPLETED_WITH_ERRORS o reenvio dá 409
 *   e devolve o id daquele lote, nunca o de um FAILED.
 *
 * Insere os lotes diretamente via JdbcTemplate (calculando o fingerprint do arquivo com
 * o mesmo SHA-256 do serviço), assim o teste é determinístico e não depende do
 * processamento em background.
 */
@SpringBootTest(webEnvironment = RANDOM_PORT)
class ReenvioAposFailedTest {

    @Autowired private lateinit var rest: TestRestTemplate
    @Autowired private lateinit var jdbc: JdbcTemplate
    @LocalServerPort private var port = 0

    private val arquivo = "fixtures/three_valid_orders.csv"
    private val fingerprint: String by lazy {
        val bytes = ClassPathResource(arquivo).inputStream.readBytes()
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    @BeforeEach
    fun limpaLotes() {
        jdbc.update("DELETE FROM import_batches")
    }

    @Test
    fun `após lote FAILED o reenvio dá 202 com lote novo e deixa o FAILED intacto`() {
        val loteFalhou = UUID.randomUUID()
        jdbc.update(
            """
            INSERT INTO import_batches (id, file_name, status, active_fingerprint, file_fingerprint,
                created_at, completed_at, total_rows, processed_rows, orders_created, row_error_count)
            VALUES (?, 'orders.csv', 'FAILED', NULL, ?, now(), now(), 3, 0, 0, 0)
            """.trimIndent(),
            loteFalhou,
            fingerprint,
        )

        val reenvio: ResponseEntity<Map<String, Any>> = upload(arquivo)
        assertThat(reenvio.statusCode).isEqualTo(HttpStatus.ACCEPTED)
        val loteNovo = UUID.fromString(reenvio.body?.get("importBatchId") as String)
        assertThat(loteNovo).isNotEqualTo(loteFalhou)

        // O lote FAILED permanece intacto (status e completed_at preservados).
        val statusAntigo = jdbc.queryForObject(
            "SELECT status FROM import_batches WHERE id = ?",
            String::class.java,
            loteFalhou,
        )
        val completedAntigo = jdbc.queryForObject(
            "SELECT completed_at FROM import_batches WHERE id = ?",
            Any::class.java,
            loteFalhou,
        )
        assertThat(statusAntigo).isEqualTo(ImportBatchStatus.FAILED.name)
        assertThat(completedAntigo).isNotNull

        // O novo lote não é FAILED.
        val statusNovo = jdbc.queryForObject(
            "SELECT status FROM import_batches WHERE id = ?",
            String::class.java,
            loteNovo,
        )
        assertThat(statusNovo).isNotEqualTo(ImportBatchStatus.FAILED.name)

        jdbc.update("DELETE FROM import_batches WHERE id = ?", loteNovo)
    }

    @Test
    fun `com lote ativo o reenvio dá 409 com o id daquele lote, nunca de um FAILED`() {
        for (status in listOf("PENDING", "PROCESSING", "COMPLETED", "COMPLETED_WITH_ERRORS")) {
            val loteAtivo = UUID.randomUUID()
            jdbc.update(
                """
                INSERT INTO import_batches (id, file_name, status, active_fingerprint, file_fingerprint,
                    created_at, total_rows, processed_rows, orders_created, row_error_count)
                VALUES (?, 'orders.csv', ?, ?, ?, now(), 3, 0, 0, 0)
                """.trimIndent(),
                loteAtivo,
                status,
                fingerprint,
                fingerprint,
            )

            val reenvio: ResponseEntity<Map<String, Any>> = upload(arquivo)
            assertThat(reenvio.statusCode).isEqualTo(HttpStatus.CONFLICT)
            assertThat(reenvio.body?.get("importBatchId")).isEqualTo(loteAtivo.toString())

            // Nunca devolve um lote FAILED no 409.
            val statusBanco = jdbc.queryForObject(
                "SELECT status FROM import_batches WHERE id = ?",
                String::class.java,
                loteAtivo,
            )
            assertThat(statusBanco).isEqualTo(status)

            jdbc.update("DELETE FROM import_batches WHERE id = ?", loteAtivo)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun upload(arquivo: String): ResponseEntity<Map<String, Any>> {
        val body = LinkedMultiValueMap<String, Any>()
        body.add("file", ClassPathResource(arquivo))
        val headers = HttpHeaders().apply { contentType = MediaType.MULTIPART_FORM_DATA }
        return rest.postForEntity(
            "http://localhost:$port/imports/orders",
            HttpEntity(body, headers),
            Map::class.java,
        ) as ResponseEntity<Map<String, Any>>
    }
}
