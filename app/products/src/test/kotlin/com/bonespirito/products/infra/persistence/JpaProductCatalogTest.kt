package com.bonespirito.products.infra.persistence

import com.bonespirito.products.application.ProductCatalog
import com.bonespirito.products.application.TechnicalFailure
import com.bonespirito.products.domain.ProductStatus
import com.bonespirito.products.domain.Sku
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal

@SpringBootTest
class JpaProductCatalogTest {
    @Autowired
    private lateinit var catalog: ProductCatalog

    @Autowired
    private lateinit var jdbc: JdbcTemplate

    @Test
    fun `le o produto gravado inclusive inativo e devolve null quando o sku nao existe`() {
        insert("FUR-1", "Furadeira", "ACTIVE")
        insert("SERRA", "Serra", "INACTIVE")
        val active = requireNotNull(catalog.find(Sku("FUR-1")))
        val inactive = requireNotNull(catalog.find(Sku("SERRA")))
        assertThat(active.name).isEqualTo("Furadeira")
        assertThat(active.category).isEqualTo("Ferramentas")
        assertThat(active.status).isEqualTo(ProductStatus.ACTIVE)
        assertThat(inactive.status).isEqualTo(ProductStatus.INACTIVE)
        assertThat(inactive.name).isEqualTo("Serra")
        assertThat(catalog.find(Sku("NADA"))).isNull()
    }

    @Test
    fun `status desconhecido vira falha tecnica`() {
        insert("TORTO", "Torto", "APAGADO")
        assertThatThrownBy { catalog.find(Sku("TORTO")) }
            .isInstanceOf(TechnicalFailure::class.java)
    }

    @Tag("integration")
    @Test
    fun `o postgres embutido e 18_7`() {
        val version = jdbc.queryForObject("select version()", String::class.java)
        assertThat(version).startsWith("PostgreSQL 18.7")
    }

    private fun insert(sku: String, name: String, status: String) {
        jdbc.update(
            """
            insert into product
            (sku, name, description, category, weight, length, width, height, status)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            sku,
            name,
            "descricao",
            "Ferramentas",
            BigDecimal("1.5000"),
            BigDecimal.ONE,
            BigDecimal.ONE,
            BigDecimal.ONE,
            status,
        )
    }
}
