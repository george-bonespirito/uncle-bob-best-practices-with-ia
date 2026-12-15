package com.bonespirito.customers.infra.conductor

import com.bonespirito.customers.application.CustomerTask
import com.bonespirito.customers.application.TaskReport
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

class HttpConductorClientTest {
    @Test
    fun `poll le a task e o attempt e o report manda o status`() {
        val reported = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/tasks/poll/customer-enrichment") { exchange ->
            val body = """
                {"taskId":"task-9","workflowInstanceId":"wf-1","retryCount":2,
                "inputData":{"orderId":"$ORDER","customerId":"$CUSTOMER"}}
            """.trimIndent().toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/api/tasks") { exchange ->
            reported.set(exchange.requestBody.bufferedReader().readText())
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        try {
            val client = HttpConductorClient("http://127.0.0.1:${server.address.port}/api")
            val task = client.poll()
            assertThat(task).isNotNull
            assertThat(task!!.workflowTaskId).isEqualTo("task-9")
            assertThat(task.attempt).isEqualTo(3)
            assertThat(task.orderId).isEqualTo(UUID.fromString(ORDER))
            assertThat(task.customerId).isEqualTo(UUID.fromString(CUSTOMER))
            client.report(task, TaskReport.COMPLETED)
            assertThat(reported.get()).contains("\"status\":\"COMPLETED\"")
            assertThat(reported.get()).contains("\"taskId\":\"task-9\"")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `poll sem task devolve null`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/tasks/poll/customer-enrichment") { exchange ->
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        server.start()
        try {
            val client = HttpConductorClient("http://127.0.0.1:${server.address.port}/api")
            assertThat(client.poll()).isNull()
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `poll que o conductor recusa sobe erro`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/tasks/poll/customer-enrichment") { exchange ->
            val body = "recusado".toByteArray()
            exchange.sendResponseHeaders(500, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val client = HttpConductorClient("http://127.0.0.1:${server.address.port}/api")
            assertThatThrownBy { client.poll() }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("500")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `report que o conductor recusa sobe erro`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/tasks") { exchange ->
            val body = "recusado".toByteArray()
            exchange.sendResponseHeaders(500, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val client = HttpConductorClient("http://127.0.0.1:${server.address.port}/api")
            val task = CustomerTask("t", "w", "t", 1, UUID.fromString(ORDER), UUID.fromString(CUSTOMER))
            assertThatThrownBy { client.report(task, TaskReport.FAILED) }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("500")
        } finally {
            server.stop(0)
        }
    }

    companion object {
        private const val ORDER = "11111111-1111-1111-1111-111111111111"
        private const val CUSTOMER = "22222222-2222-2222-2222-222222222222"
    }
}
