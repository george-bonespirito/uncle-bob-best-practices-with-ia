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
import com.fasterxml.jackson.core.JacksonException
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.util.UUID

@Repository
class JpaOrderUpdateQueue(
    private val jdbc: JdbcTemplate,
    private val json: ObjectMapper,
) : OrderUpdateQueue {

    override fun enqueue(event: UpdateEvent): Boolean {
        val result = event.command.enrichment
        val payload = if (result.outcome == EnrichmentOutcome.FAILURE) {
            null
        } else {
            json.writeValueAsString(result)
        }
        try {
            val inserted = jdbc.update(
                INSERT,
                event.command.resultId,
                event.command.orderId,
                result.task.name,
                result.outcome.name,
                result.failureCode,
                event.attempt,
                Timestamp.from(event.occurredAt),
                payload,
            )
            return inserted == 1
        } catch (duplicate: DataIntegrityViolationException) {
            if (uniqueViolation(duplicate)) return false
            throw duplicate
        }
    }

    /**
     * A linha que não vira comando (JSON ou step ilegível) fica FAILED
     * na mesma transação, com a reivindicação já contada, e a fila segue.
     * Voltar atrás deixaria a linha PENDING e travaria as de trás.
     */
    override fun claim(): ClaimedUpdate? {
        fun motivo(error: Throwable): String {
            var current: Throwable? = error
            var chosen = error.javaClass.simpleName
            while (current != null) {
                val message = current.message
                if (!message.isNullOrBlank()) {
                    chosen = "${current.javaClass.simpleName}: $message"
                }
                current = current.cause
            }
            return chosen.take(DETAIL_LIMIT)
        }
        while (true) {
            val id = lockPending() ?: return null
            jdbc.update(MARK_CLAIMED, id)
            try {
                return jdbc.query(SELECT_ONE, claimedMapper(), id).first()
            } catch (error: IllegalArgumentException) {
                jdbc.update(FAIL, motivo(error), id)
            } catch (error: JacksonException) {
                jdbc.update(FAIL, motivo(error), id)
            }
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

    private fun claimedMapper(): RowMapper<ClaimedUpdate> = RowMapper { rs, _ ->
        ClaimedUpdate(command = toCommand(rs), applyAttempts = rs.getInt("apply_attempts"))
    }

    private fun lineMapper(): RowMapper<UpdateLine> = RowMapper { rs, _ ->
        UpdateLine(
            resultId = asUuid(rs.getObject("result_id")),
            status = UpdateLineStatus.valueOf(rs.getString("line_status")),
            applyAttempts = rs.getInt("apply_attempts"),
            failureDetail = rs.getString("failure_detail"),
        )
    }

    private fun toCommand(rs: ResultSet): ProcessingResultCommand {
        val resultId = asUuid(rs.getObject("result_id"))
        val orderId = asUuid(rs.getObject("order_id"))
        val payload = rs.getString("payload")
        val result = if (payload == null) {
            EnrichmentResult(
                task = EnrichmentTask.valueOf(rs.getString("step_type")),
                outcome = EnrichmentOutcome.valueOf(rs.getString("outcome")),
                failureCode = rs.getString("failure_reason"),
            )
        } else {
            json.readValue(payload, EnrichmentResult::class.java)
        }
        return ProcessingResultCommand(resultId, orderId, result)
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
