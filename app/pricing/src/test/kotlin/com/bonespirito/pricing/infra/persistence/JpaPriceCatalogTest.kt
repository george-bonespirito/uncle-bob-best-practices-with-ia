package com.bonespirito.pricing.infra.persistence

import com.bonespirito.pricing.application.PriceCatalog
import com.bonespirito.pricing.application.TechnicalFailure
import com.bonespirito.pricing.domain.Sku
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate

@SpringBootTest
class JpaPriceCatalogTest {
    @Autowired
    private lateinit var catalog: PriceCatalog

    @Autowired
    private lateinit var jdbc: JdbcTemplate

    @Test
    fun `le o preco gravado em texto e devolve null quando o sku nao existe`() {
        insert("SKU-1", "12.50", "BRL")
        insert("SKU-0", "0.00", "BRL")
        val price = requireNotNull(catalog.find(Sku("SKU-1")))
        assertThat(price.amount.toPlainString()).isEqualTo("12.50")
        assertThat(price.amount.scale()).isEqualTo(2)
        assertThat(price.amount).isEqualByComparingTo("12.50")
        assertThat(price.currency.code).isEqualTo("BRL")
        val zero = requireNotNull(catalog.find(Sku("SKU-0")))
        assertThat(zero.amount.toPlainString()).isEqualTo("0.00")
        assertThat(catalog.find(Sku("NADA"))).isNull()
    }

    @Test
    fun `amount que nao e decimal ou moeda fora de 3 letras o banco recusa`() {
        assertThatThrownBy { insert("RUIM", "abc", "BRL") }
            .isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy { insert("CURTA", "12.50", "BR") }
            .isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy { insert("BAIXA", "12.50", "brl") }
            .isInstanceOf(DataAccessException::class.java)
    }

    @Test
    fun `preco negativo gravado vira falha tecnica`() {
        insert("NEG", "-1.00", "BRL")
        assertThatThrownBy { catalog.find(Sku("NEG")) }
            .isInstanceOf(TechnicalFailure::class.java)
    }

    @Tag("integration")
    @Test
    fun `o postgres embutido e 18_7`() {
        val version = jdbc.queryForObject("select version()", String::class.java)
        assertThat(version).startsWith("PostgreSQL 18.7")
    }

    private fun insert(sku: String, amount: String, currency: String) {
        jdbc.update(
            "insert into unit_price (sku, amount, currency) values (?, ?, ?)",
            sku,
            amount,
            currency,
        )
    }
}
