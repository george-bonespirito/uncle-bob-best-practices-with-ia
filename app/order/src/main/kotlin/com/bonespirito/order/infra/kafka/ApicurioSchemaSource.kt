package com.bonespirito.order.infra.kafka

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration

/**
 * `GET {base}/ids/globalIds/{id}` da API v2 do Apicurio. O corpo é o Avro.
 * Timeout de rede vira [SchemaLookupTimeoutException]; o resto é permanente.
 */
class ApicurioSchemaSource(
    private val baseUrl: String,
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(CONNECT).build(),
    private val timeout: Duration = READ,
) : SchemaSource {
    override fun schema(globalId: Long): String {
        val request = HttpRequest.newBuilder(URI.create("${baseUrl.trimEnd('/')}/ids/globalIds/$globalId"))
            .timeout(timeout)
            .GET()
            .build()
        val sent = runCatching { client.send(request, HttpResponse.BodyHandlers.ofString()) }
        val response = sent.getOrElse { throw lookupFailure(it) }
        if (response.statusCode() != OK) {
            throw ResultDeserializationException("registro")
        }
        return response.body()
    }

    private fun lookupFailure(error: Throwable): RuntimeException {
        var current: Throwable? = error
        while (current != null) {
            if (current is HttpTimeoutException) {
                return SchemaLookupTimeoutException(error)
            }
            current = current.cause
        }
        return ResultDeserializationException("registro", error)
    }

    private companion object {
        const val OK = 200
        val CONNECT: Duration = Duration.ofSeconds(2)
        val READ: Duration = Duration.ofSeconds(2)
    }
}
