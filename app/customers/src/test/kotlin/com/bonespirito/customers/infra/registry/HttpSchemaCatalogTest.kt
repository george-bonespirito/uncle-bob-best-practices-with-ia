package com.bonespirito.customers.infra.registry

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
import java.time.Duration
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession

class HttpSchemaCatalogTest {
    private val artifact = HttpSchemaCatalog.ARTIFACT
    private val schema = """{"type":"record","name":"N","fields":[]}"""

    @Test
    fun `cria o artifact grava BACKWARD e devolve o id`() {
        val hits = CopyOnWriteArrayList<String>()
        val server = server { method, path, _ ->
            hits += "$method $path"
            when {
                method == "GET" && path.endsWith("/meta") -> 404 to ""
                method == "POST" && path.endsWith("/artifacts") -> 201 to """{"globalId":11}"""
                method == "POST" && path.endsWith("/rules") -> 201 to """{"type":"COMPATIBILITY"}"""
                else -> 500 to ""
            }
        }
        try {
            val id = client(server).globalId(schema)
            assertThat(id).isEqualTo(11L)
            assertThat(hits).anyMatch { it.startsWith("POST ") && it.endsWith("/rules") }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `schema igual reusa o id global`() {
        val server = server { method, path, _ ->
            when {
                method == "GET" && path.endsWith("/meta") -> 200 to """{"globalId":11}"""
                method == "GET" && path.endsWith("/$artifact") -> 200 to schema
                else -> 500 to "nao devia"
            }
        }
        try {
            assertThat(client(server).globalId(schema)).isEqualTo(11L)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `schema diferente ganha versao nova`() {
        val other = """{"type":"record","name":"Outro","fields":[{"name":"a","type":"string","default":""}]}"""
        val server = server { method, path, _ ->
            when {
                method == "GET" && path.endsWith("/meta") -> 200 to """{"globalId":11}"""
                method == "GET" && path.endsWith("/$artifact") -> 200 to schema
                method == "POST" && path.endsWith("/versions") -> 200 to """{"globalId":12}"""
                else -> 500 to ""
            }
        }
        try {
            assertThat(client(server).globalId(other)).isEqualTo(12L)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `mudanca incompativel sobe IncompatibleSchema`() {
        val server = server { method, path, _ ->
            when {
                method == "GET" && path.endsWith("/meta") -> 200 to """{"globalId":11}"""
                method == "GET" && path.endsWith("/$artifact") ->
                    200 to """{"type":"record","name":"Outro","fields":[]}"""
                method == "POST" && path.endsWith("/versions") -> 409 to """{"message":"BACKWARD"}"""
                else -> 500 to ""
            }
        }
        try {
            assertThatThrownBy { client(server).globalId(schema) }
                .isInstanceOf(IncompatibleSchema::class.java)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `o prazo de leitura chega no request inclusive no POST do registro`() {
        val padrao = CapturingClient()
        assertThat(HttpSchemaCatalog("http://127.0.0.1:9", padrao).globalId(schema)).isEqualTo(11L)
        assertThat(padrao.methods).contains("POST")
        assertThat(padrao.timeouts).isNotEmpty.containsOnly(Optional.of(Duration.ofSeconds(2)))

        val injetado = CapturingClient()
        val prazo = Duration.ofSeconds(30)
        assertThat(HttpSchemaCatalog("http://127.0.0.1:9", injetado, prazo).globalId(schema)).isEqualTo(11L)
        assertThat(injetado.methods).contains("POST")
        assertThat(injetado.timeouts).containsOnly(Optional.of(prazo))
    }

    /**
     * Produção espera 2 s. O prazo aqui só evita o travamento na partida a frio.
     * HTTP/1.1 direto no servidor local, sem proxy.
     */
    private fun client(server: HttpServer): HttpSchemaCatalog {
        val http = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(PRAZO)
            .build()
        return HttpSchemaCatalog(
            "http://127.0.0.1:${server.address.port}/apis/registry/v2",
            http,
            PRAZO,
        )
    }

    private companion object {
        val PRAZO: Duration = Duration.ofSeconds(30)
    }

    private fun server(
        handle: (method: String, path: String, body: String) -> Pair<Int, String>,
    ): HttpServer {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/") { exchange ->
            val body = exchange.requestBody.bufferedReader().readText()
            val (status, response) = handle(exchange.requestMethod, exchange.requestURI.path, body)
            val bytes = response.toByteArray()
            exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) {
                exchange.responseBody.use { it.write(bytes) }
            } else {
                exchange.close()
            }
        }
        http.start()
        return http
    }
}

/** Registra `request.timeout()`. 404 na meta e 201 no POST de criação, sem rede. */
private class CapturingClient : HttpClient() {
    val timeouts = mutableListOf<Optional<Duration>>()
    val methods = mutableListOf<String>()

    override fun <T : Any> send(
        request: HttpRequest,
        responseBodyHandler: HttpResponse.BodyHandler<T>,
    ): HttpResponse<T> {
        timeouts += request.timeout()
        methods += request.method()
        val path = request.uri().path
        val (status, body) = when {
            request.method() == "GET" && path.endsWith("/meta") -> 404 to ""
            request.method() == "POST" && path.endsWith("/artifacts") -> 201 to """{"globalId":11}"""
            request.method() == "POST" && path.endsWith("/rules") -> 201 to """{"type":"COMPATIBILITY"}"""
            else -> 500 to ""
        }
        return answered(request, status, body)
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

    private fun <T : Any> answered(request: HttpRequest, status: Int, payload: String): HttpResponse<T> =
        object : HttpResponse<T> {
            override fun statusCode(): Int = status

            @Suppress("UNCHECKED_CAST")
            override fun body(): T = payload as T
            override fun request(): HttpRequest = request
            override fun uri(): URI = request.uri()
            override fun headers(): HttpHeaders = HttpHeaders.of(emptyMap()) { _, _ -> true }
            override fun sslSession(): Optional<SSLSession> = Optional.empty()
            override fun previousResponse(): Optional<HttpResponse<T>> = Optional.empty()
            override fun version(): Version = Version.HTTP_1_1
        }
}
