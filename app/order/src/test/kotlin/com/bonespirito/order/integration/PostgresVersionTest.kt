package com.bonespirito.order.integration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.sql.DriverManager

/**
 * Confere que o banco embutido é realmente o PostgreSQL 18.7 (registro da revisão da ADR
 * 0006). Se a versão mudar sem querer, este teste quebra de propósito.
 *
 * Só roda na task `integrationTest`: está marcado `integration` e a task `test` exclui
 * essa tag, então o `check` (H2) não o executa.
 */
@Tag("integration")
class PostgresVersionTest {

    @Test
    fun `o banco embutido reporta a versao PostgreSQL 18_7`() {
        val url = checkNotNull(System.getProperty("integration.postgres.jdbcUrl")) {
            "integration.postgres.jdbcUrl ausente — o EmbeddedPostgresSessionListener não subiu o banco"
        }
        val username = System.getProperty("integration.postgres.username", "postgres")
        val password = System.getProperty("integration.postgres.password", "postgres")

        DriverManager.getConnection(url, username, password).use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT version()").use { rs ->
                    assertThat(rs.next()).isTrue()
                    assertThat(rs.getString(1)).startsWith("PostgreSQL 18.7")
                }
            }
        }
    }
}
