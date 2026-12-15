package com.bonespirito.order.infra.kafka

import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetSocketAddress
import java.net.http.HttpClient
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ApicurioSchemaSourceTest {
    @Test
    fun `busca o schema pelo id global`() {
        val schema = """{"type":"string"}"""
        val server = server { exchange ->
            val body = schema.toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.use {
            assertThat(cliente(it.address.port).schema(7)).isEqualTo(schema)
        }
    }

    @Test
    fun `status que nao e 200 e permanente`() {
        val server = server { exchange ->
            exchange.sendResponseHeaders(404, 0)
            exchange.close()
        }
        server.use {
            val erro = assertThrows<RuntimeException> { cliente(it.address.port).schema(7) }
            check(erro is ResultDeserializationException) {
                "status 404 deveria ser permanente e foi ${erro::class.simpleName}: ${erro.message}"
            }
        }
    }

    @Test
    fun `timeout de rede e a excecao transitoria`() {
        val release = CountDownLatch(1)
        val server = server { exchange ->
            release.await(5, TimeUnit.SECONDS)
            exchange.close()
        }
        server.use {
            val source = cliente(it.address.port, Duration.ofMillis(200))
            assertThatThrownBy { source.schema(8) }.isInstanceOf(SchemaLookupTimeoutException::class.java)
            release.countDown()
        }
    }

    /**
     * O cliente de produção espera 2s. No build da imagem (1 worker, heap 512m)
     * o 404 não voltou nesse prazo e a linha 35 viu [SchemaLookupTimeoutException].
     * Aqui o prazo é só do teste: HTTP/1.1 direto no servidor local, sem proxy.
     */
    private fun cliente(port: Int, leitura: Duration = PRAZO): ApicurioSchemaSource {
        val http = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(PRAZO)
            .build()
        return ApicurioSchemaSource("http://127.0.0.1:$port/apis/registry/v2", http, leitura)
    }

    private fun server(handler: com.sun.net.httpserver.HttpHandler): HttpServer {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/") { exchange -> handler.handle(exchange) }
        http.start()
        return http
    }

    private fun HttpServer.use(block: (HttpServer) -> Unit) {
        try {
            block(this)
        } finally {
            stop(0)
        }
    }

    private companion object {
        val PRAZO: Duration = Duration.ofSeconds(30)
    }
}
