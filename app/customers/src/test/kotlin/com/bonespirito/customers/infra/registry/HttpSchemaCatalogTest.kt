package com.bonespirito.customers.infra.registry

import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.http.HttpClient
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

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
