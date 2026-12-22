package com.bonespirito.products.infra.persistence

import com.bonespirito.products.application.ProductCatalog
import com.bonespirito.products.application.TechnicalFailure
import com.bonespirito.products.domain.Sku
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.CannotCreateTransactionException

/**
 * Porta 1 fechada de verdade. A URL fica na anotação para valer mesmo quando
 * o integrationTest publica o JDBC do Postgres embutido.
 */
@SpringBootTest(
    properties = [
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/products?connectTimeout=1",
        "spring.datasource.username=products",
        "spring.datasource.password=products",
        "spring.datasource.driver-class-name=org.postgresql.Driver",
        "spring.datasource.hikari.connection-timeout=1000",
        "spring.datasource.hikari.initialization-fail-timeout=-1",
        "spring.datasource.hikari.minimum-idle=0",
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect",
        "spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false",
        "spring.sql.init.mode=never",
        "products.worker.enabled=false",
    ],
)
class JpaProductCatalogDownTest {
    @Autowired
    private lateinit var catalog: ProductCatalog

    @Test
    fun `porta fechada do banco vira falha tecnica`() {
        assertThatThrownBy { catalog.find(Sku("FUR-1")) }
            .isInstanceOf(TechnicalFailure::class.java)
            .hasCauseInstanceOf(CannotCreateTransactionException::class.java)
    }
}
