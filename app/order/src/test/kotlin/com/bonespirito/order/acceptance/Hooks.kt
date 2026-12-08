package com.bonespirito.order.acceptance

import com.bonespirito.order.support.ProcessamentoEmBackground
import io.cucumber.java.Before
import org.springframework.jdbc.core.JdbcTemplate

class Hooks(
    private val jdbcTemplate: JdbcTemplate,
    private val processamento: ProcessamentoEmBackground,
) {

    @Before
    fun limpaEstadoEntreCenarios() {
        // O cenário "processa em background" devolve 202 sem esperar o executor.
        // A limpeza só roda quando essa tarefa sai: senão o DELETE de orders
        // pega o insert de order_items no meio.
        processamento.aguardaTerminar()
        jdbcTemplate.execute("DELETE FROM applied_processing_result")
        jdbcTemplate.execute("DELETE FROM enrichment_task_state")
        jdbcTemplate.execute("DELETE FROM order_items")
        jdbcTemplate.execute("DELETE FROM orders")
        jdbcTemplate.execute("DELETE FROM import_batch_row_errors")
        jdbcTemplate.execute("DELETE FROM import_batches")
    }
}
