package com.bonespirito.order.infra.persistence

import com.bonespirito.order.application.ProcessingResultCommand
import com.bonespirito.order.application.port.ClaimedUpdate
import com.bonespirito.order.application.port.OrderUpdateQueue
import com.bonespirito.order.application.port.UpdateEvent
import com.bonespirito.order.application.port.UpdateLine
import com.bonespirito.order.application.port.UpdateLineStatus
import com.bonespirito.order.domain.policy.EnrichmentOutcome
import com.bonespirito.order.domain.policy.EnrichmentResult
import com.bonespirito.order.domain.policy.EnrichmentTask
import com.fasterxml.jackson.databind.JsonMappingException
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.dao.DataAccessException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.sql.SQLException
import java.sql.Timestamp
import java.util.UUID

@Repository
class JpaOrderUpdateQueue(
    private val jdbc: JdbcTemplate,
    private val json: ObjectMapper,
    transactionManager: PlatformTransactionManager,
) : OrderUpdateQueue {

    private val inserts = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    /**
     * A chave duplicada no PostgreSQL aborta a transação em que o insert
     * rodou. A gravação vai numa transação própria: o chamador segue.
     */
    override fun enqueue(event: UpdateEvent): Boolean {
        val result = event.command.enrichment
        val payload = if (result.outcome == EnrichmentOutcome.FAILURE) {
            null
        } else {
            json.writeValueAsString(result)
        }
        return try {
            inserts.execute<Boolean> {
                jdbc.update(
                    INSERT,
                    event.command.resultId,
                    event.command.orderId,
                    result.task.name,
                    result.outcome.name,
                    result.failureCode,
                    event.attempt,
                    Timestamp.from(event.occurredAt),
                    payload,
                ) == 1
            } ?: false
        } catch (duplicate: DataIntegrityViolationException) {
            if (uniqueViolation(duplicate)) false else throw duplicate
        }
    }

    /**
     * Qualquer falha ao converter o payload marca a linha FAILED na mesma
     * transação, com a reivindicação já contada, e a fila segue.
     * A leitura do banco fica fora dessa conversão: erro de SQL não vira
     * linha ilegível, a transação volta atrás e a linha continua PENDING.
     */
    override fun claim(): ClaimedUpdate? {
        fun persists(error: Throwable): Boolean {
            var current: Throwable? = error
            while (current != null) {
                if (current is DataAccessException || current is SQLException) return true
                current = current.cause
            }
            return false
        }
        while (true) {
            val id = lockPending() ?: return null
            jdbc.update(MARK_CLAIMED, id)
            val row = jdbc.query(
                SELECT_ONE,
                { rs, _ ->
                    arrayOf(
                        rs.getString("result_id"),
                        rs.getString("order_id"),
                        rs.getString("step_type"),
                        rs.getString("outcome"),
                        rs.getString("failure_reason"),
                        rs.getString("payload"),
                        rs.getInt("apply_attempts").toString(),
                    )
                },
                id,
            ).first()
            val converted = runCatching { toCommand(row) }
            converted.getOrNull()?.let { command ->
                return ClaimedUpdate(command, row[ATTEMPTS]!!.toInt())
            }
            val error = converted.exceptionOrNull()!!
            if (persists(error)) throw error
            jdbc.update(FAIL, motivo(error), id)
        }
    }

    override fun close(resultId: UUID, attempts: Int) {
        jdbc.update(CLOSE, attempts, resultId)
    }

    override fun fail(resultId: UUID, reason: String) {
        jdbc.update(FAIL, reason.take(DETAIL_LIMIT), resultId)
    }

    override fun release(resultId: UUID) {
        jdbc.update(RELEASE, resultId)
    }

    override fun requeue(resultId: UUID) {
        jdbc.update(REQUEUE, resultId)
    }

    override fun find(resultId: UUID): UpdateLine? = readLine(resultId)

    private fun lockPending(): UUID? =
        jdbc.query(LOCK_PENDING) { rs, _ -> asUuid(rs.getObject(1)) }.firstOrNull()

    private fun readLine(id: UUID): UpdateLine? =
        jdbc.query(SELECT_LINE, lineMapper(), id).firstOrNull()

    private fun lineMapper(): RowMapper<UpdateLine> = RowMapper { rs, _ ->
        UpdateLine(
            resultId = asUuid(rs.getObject("result_id")),
            status = UpdateLineStatus.valueOf(rs.getString("line_status")),
            applyAttempts = rs.getInt("apply_attempts"),
            failureDetail = rs.getString("failure_detail"),
        )
    }

    private fun toCommand(row: Array<String?>): ProcessingResultCommand {
        val payload = row[PAYLOAD]
        val result = if (payload == null) {
            EnrichmentResult(
                task = EnrichmentTask.valueOf(requireNotNull(row[STEP]) { "step_type" }),
                outcome = EnrichmentOutcome.valueOf(requireNotNull(row[OUTCOME]) { "outcome" }),
                failureCode = row[FAILURE],
            )
        } else {
            json.readValue(payload, EnrichmentResult::class.java)
                ?: throw IllegalArgumentException("payload")
        }
        return ProcessingResultCommand(
            UUID.fromString(requireNotNull(row[RESULT_ID]) { "result_id" }),
            UUID.fromString(requireNotNull(row[ORDER_ID]) { "order_id" }),
            result,
        )
    }

    /**
     * Classe e caminho do campo. O valor que veio no payload não entra:
     * ele já está na própria linha e não pode ir para log nem alerta.
     */
    private fun motivo(error: Throwable): String {
        var current: Throwable? = error
        var field: String? = null
        while (current != null) {
            val mapped = (current as? JsonMappingException)?.path.orEmpty()
            if (mapped.isNotEmpty()) {
                field = mapped.joinToString(".") { it.fieldName ?: it.index.toString() }
            } else if (field == null) {
                val text = current.message.orEmpty().replace(QUOTED, "")
                val chain = CHAIN.findAll(text).map { it.groupValues[1] }.toList()
                field = if (chain.isNotEmpty()) {
                    chain.joinToString(".")
                } else {
                    PARAMETER.findAll(text).lastOrNull()?.groupValues?.get(1)
                        ?: ENUM_CONSTANT.find(text)?.groupValues?.get(1)
                }
            }
            current = current.cause
        }
        return "${error.javaClass.simpleName}: ${field ?: "payload"}".take(DETAIL_LIMIT)
    }

    private fun asUuid(value: Any): UUID = value as? UUID ?: UUID.fromString(value.toString())

    private fun uniqueViolation(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if ((current as? SQLException)?.sqlState == UNIQUE_VIOLATION) return true
            current = current.cause
        }
        return false
    }

    private companion object {
        const val DETAIL_LIMIT = 500
        const val UNIQUE_VIOLATION = "23505"
        const val RESULT_ID = 0
        const val ORDER_ID = 1
        const val STEP = 2
        const val OUTCOME = 3
        const val FAILURE = 4
        const val PAYLOAD = 5
        const val ATTEMPTS = 6
        val QUOTED = Regex(""""[^"]*"|'[^']*'""")
        val PARAMETER = Regex("""parameter (\w+)""")
        val ENUM_CONSTANT = Regex("""No enum constant (?:\w+\.)+(\w+)""")
        val CHAIN = Regex("""\["(\w+)"\]""")
        const val INSERT = """
            INSERT INTO order_update_event (
                result_id, order_id, step_type, outcome, failure_reason, attempt,
                occurred_at, payload, line_status, apply_attempts
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', 0)
            """
        const val LOCK_PENDING = """
            SELECT result_id FROM order_update_event
            WHERE line_status = 'PENDING'
            ORDER BY occurred_at, result_id
            LIMIT 1
            FOR UPDATE SKIP LOCKED
            """
        const val MARK_CLAIMED = """
            UPDATE order_update_event
            SET line_status = 'CLAIMED', apply_attempts = apply_attempts + 1
            WHERE result_id = ?
            """
        const val CLOSE = """
            UPDATE order_update_event
            SET line_status = 'DONE', apply_attempts = ?, failure_detail = NULL
            WHERE result_id = ?
            """
        const val FAIL = """
            UPDATE order_update_event
            SET line_status = 'FAILED', failure_detail = ?
            WHERE result_id = ?
            """
        const val RELEASE = """
            UPDATE order_update_event
            SET line_status = 'PENDING'
            WHERE result_id = ? AND line_status = 'CLAIMED'
            """
        const val REQUEUE = """
            UPDATE order_update_event
            SET line_status = 'PENDING', failure_detail = NULL
            WHERE result_id = ? AND line_status = 'FAILED'
            """
        const val SELECT_ONE = """
            SELECT result_id, order_id, step_type, outcome, failure_reason, payload, apply_attempts
            FROM order_update_event WHERE result_id = ?
            """
        const val SELECT_LINE = """
            SELECT result_id, line_status, apply_attempts, failure_detail
            FROM order_update_event WHERE result_id = ?
            """
    }
}
