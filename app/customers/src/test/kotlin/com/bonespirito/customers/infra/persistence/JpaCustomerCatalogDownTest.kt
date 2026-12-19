package com.bonespirito.customers.infra.persistence

import com.bonespirito.customers.application.CustomerCatalog
import com.bonespirito.customers.application.TechnicalFailure
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.CannotCreateTransactionException
import java.util.UUID

/**
 * Porta 1 fechada de verdade. A URL fica na anotação para valer mesmo quando
 * o integrationTest publica o JDBC do Postgres embutido.
 */
@SpringBootTest(
    properties = [
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/customers?connectTimeout=1",
        "spring.datasource.username=customers",
        "spring.datasource.password=customers",
        "spring.datasource.driver-class-name=org.postgresql.Driver",
        "spring.datasource.hikari.connection-timeout=1000",
        "spring.datasource.hikari.initialization-fail-timeout=-1",
        "spring.datasource.hikari.minimum-idle=0",
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect",
        "spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false",
        "spring.sql.init.mode=never",
        "customers.worker.enabled=false",
    ],
)
class JpaCustomerCatalogDownTest {
    @Autowired
    private lateinit var catalog: CustomerCatalog

    @Test
    fun `porta fechada do banco vira falha tecnica`() {
        assertThatThrownBy { catalog.find(UUID.randomUUID()) }
            .isInstanceOf(TechnicalFailure::class.java)
            .hasCauseInstanceOf(CannotCreateTransactionException::class.java)
    }
}
