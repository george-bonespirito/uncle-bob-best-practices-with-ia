package com.bonespirito.customers.infra.conductor

import com.bonespirito.customers.application.CustomerTask
import com.bonespirito.customers.application.TaskReport
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.net.Authenticator
import java.net.CookieHandler
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession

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
    fun `uuid ruim reporta FAILED_WITH_TERMINAL_ERROR e nao devolve task`() {
        termina("orderId" to "nao-e-uuid", "customerId" to CUSTOMER)
        termina("orderId" to ORDER, "customerId" to "nao-e-uuid")
    }

    @Test
    fun `lista de skus vazia nao e desta task e o poll segue sem report`() {
        val input = """{"orderId":"$ORDER","customerId":"$CUSTOMER","skus":[]}"""
        val (server, reported) = servidor(
            """{"taskId":"task-9","workflowInstanceId":"wf-1","inputData":$input}""",
        )
        try {
            val task = cliente(server.address.port).poll()
            assertThat(task).isNotNull
            assertThat(task!!.orderId).isEqualTo(UUID.fromString(ORDER))
            assertThat(task.customerId).isEqualTo(UUID.fromString(CUSTOMER))
            assertThat(reported.get()).isNull()
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `o prazo de leitura chega no request`() {
        val padrao = CapturingClient()
        assertThat(HttpConductorClient("http://127.0.0.1:9/api", padrao).poll()).isNull()
        assertThat(padrao.timeouts.single()).isEqualTo(Optional.of(Duration.ofSeconds(2)))

        val injetado = CapturingClient()
        val prazo = Duration.ofSeconds(30)
        val client = HttpConductorClient("http://127.0.0.1:9/api", injetado, prazo)
        assertThat(client.poll()).isNull()
        client.report(
            CustomerTask("t", "w", "t", 1, UUID.fromString(ORDER), UUID.fromString(CUSTOMER)),
            TaskReport.COMPLETED,
        )
        assertThat(injetado.timeouts).hasSize(2).containsOnly(Optional.of(prazo))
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
    private fun termina(vararg campos: Pair<String, String>) {
        val input = campos.joinToString(",") { (chave, valor) -> "\"$chave\":\"$valor\"" }
        val (server, reported) = servidor(
            """{"taskId":"task-9","workflowInstanceId":"wf-1","inputData":{$input}}""",
        )
        try {
            assertThat(cliente(server.address.port).poll()).isNull()
            assertThat(reported.get()).contains("\"status\":\"FAILED_WITH_TERMINAL_ERROR\"")
            assertThat(reported.get()).contains("\"taskId\":\"task-9\"")
            assertThat(reported.get()).contains("\"workflowInstanceId\":\"wf-1\"")
        } finally {
            server.stop(0)
        }
    }

    private fun servidor(body: String): Pair<HttpServer, AtomicReference<String?>> {
        val reported = AtomicReference<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/tasks/poll/customer-enrichment") { exchange ->
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/api/tasks") { exchange ->
            reported.set(exchange.requestBody.bufferedReader().readText())
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        return server to reported
    }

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

/** Registra `request.timeout()` e responde 204, sem rede. */
private class CapturingClient : HttpClient() {
    val timeouts = mutableListOf<Optional<Duration>>()

    override fun <T : Any> send(
        request: HttpRequest,
        responseBodyHandler: HttpResponse.BodyHandler<T>,
    ): HttpResponse<T> {
        timeouts += request.timeout()
        return emptyResponse(request)
    }

    override fun <T : Any> sendAsync(
        request: HttpRequest,
        responseBodyHandler: HttpResponse.BodyHandler<T>,
    ): CompletableFuture<HttpResponse<T>> = unsupported()

    override fun <T : Any> sendAsync(
        request: HttpRequest,
        responseBodyHandler: HttpResponse.BodyHandler<T>,
        pushPromiseHandler: HttpResponse.PushPromiseHandler<T>,
    ): CompletableFuture<HttpResponse<T>> = unsupported()

    override fun cookieHandler(): Optional<CookieHandler> = Optional.empty()

    override fun connectTimeout(): Optional<Duration> = Optional.empty()

    override fun followRedirects(): Redirect = Redirect.NEVER

    override fun proxy(): Optional<ProxySelector> = Optional.empty()

    override fun sslContext(): SSLContext = SSLContext.getDefault()

    override fun sslParameters(): SSLParameters = SSLParameters()

    override fun authenticator(): Optional<Authenticator> = Optional.empty()

    override fun version(): Version = Version.HTTP_1_1

    override fun executor(): Optional<Executor> = Optional.empty()

    private fun unsupported(): Nothing = error("não usado")

    private fun <T : Any> emptyResponse(request: HttpRequest): HttpResponse<T> =
        object : HttpResponse<T> {
            override fun statusCode(): Int = 204

            @Suppress("UNCHECKED_CAST")
            override fun body(): T = "" as T
            override fun request(): HttpRequest = request
            override fun uri(): URI = request.uri()
            override fun headers(): HttpHeaders = HttpHeaders.of(emptyMap()) { _, _ -> true }
            override fun sslSession(): Optional<SSLSession> = Optional.empty()
            override fun previousResponse(): Optional<HttpResponse<T>> = Optional.empty()
            override fun version(): Version = Version.HTTP_1_1
        }
}
