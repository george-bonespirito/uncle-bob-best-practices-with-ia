package com.bonespirito.customers.infra.persistence

import com.bonespirito.customers.application.CustomerCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import java.util.UUID

@SpringBootTest
class JpaCustomerCatalogTest {
    @Autowired
    private lateinit var catalog: CustomerCatalog

    @Autowired
    private lateinit var jdbc: JdbcTemplate

    @Test
    fun `le o customer gravado e devolve null quando o id nao existe`() {
        val id = UUID.randomUUID()
        val address = UUID.randomUUID()
        jdbc.update(
            "insert into customer (id, name, document, default_delivery_address_id) values (?, ?, ?, ?)",
            id,
            "Ada Lovelace",
            "52998224725",
            address,
        )
        val found = requireNotNull(catalog.find(id))
        assertThat(found.name).isEqualTo("Ada Lovelace")
        assertThat(found.document.digits).isEqualTo("52998224725")
        assertThat(found.defaultDeliveryAddress.id).isEqualTo(address)
        assertThat(catalog.find(UUID.randomUUID())).isNull()
    }

    @Tag("integration")
    @Test
    fun `o postgres embutido e 18_7`() {
        val version = jdbc.queryForObject("select version()", String::class.java)
        assertThat(version).startsWith("PostgreSQL 18.7")
    }
}
