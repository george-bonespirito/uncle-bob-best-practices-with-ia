package com.bonespirito.customers.infra.conductor

import com.bonespirito.customers.application.CustomerTask
import com.bonespirito.customers.application.TaskReport
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.http.HttpClient
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
            val client = cliente(server.address.port)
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
            val client = cliente(server.address.port)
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
            val client = cliente(server.address.port)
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
            val client = cliente(server.address.port)
            val task = CustomerTask("t", "w", "t", 1, UUID.fromString(ORDER), UUID.fromString(CUSTOMER))
            assertThatThrownBy { client.report(task, TaskReport.FAILED) }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("500")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `leitura curta com servidor parado estoura timeout`() {
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/tasks/poll/customer-enrichment") { exchange ->
            release.await(5, TimeUnit.SECONDS)
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        server.start()
        try {
            val client = cliente(server.address.port, Duration.ofMillis(200))
            assertThatThrownBy { client.poll() }.isInstanceOf(HttpTimeoutException::class.java)
        } finally {
            release.countDown()
            server.stop(0)
        }
    }

    /**
     * Produção espera 2 s. O primeiro teste da classe paga a partida a frio do servidor
     * e do cliente; na CI de 1 núcleo isso passou de 2 s. O prazo aqui só evita o travamento.
     * HTTP/1.1 direto no servidor local, sem proxy.
     */
    private fun cliente(port: Int, leitura: Duration = PRAZO): HttpConductorClient {
        val http = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(PRAZO)
            .build()
        return HttpConductorClient("http://127.0.0.1:$port/api", http, leitura)
    }

    companion object {
        private const val ORDER = "11111111-1111-1111-1111-111111111111"
        private const val CUSTOMER = "22222222-2222-2222-2222-222222222222"
        private val PRAZO: Duration = Duration.ofSeconds(30)
    }
}
