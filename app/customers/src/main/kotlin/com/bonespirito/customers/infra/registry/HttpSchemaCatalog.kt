package com.bonespirito.customers.infra.registry

import com.fasterxml.jackson.databind.ObjectMapper
import org.apache.avro.Schema
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * API v2 do Apicurio, o mesmo major que o DE-5 consulta.
 * Grupo `default`, artifact no nome do record. A regra BACKWARD entra na criação.
 */
class HttpSchemaCatalog(
    private val baseUrl: String,
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(CONNECT).build(),
    private val readTimeout: Duration = READ,
    private val group: String = GROUP,
    private val artifactId: String = ARTIFACT,
) : SchemaCatalog {
    private val json = ObjectMapper()

    override fun globalId(schema: String): Long {
        val meta = get("${artifact()}/meta")
        return when (meta.status) {
            NOT_FOUND -> create(schema)
            OK -> resolveExisting(schema, meta.body)
            else -> error("registro respondeu ${meta.status} na meta")
        }
    }

    private fun resolveExisting(schema: String, metaBody: String): Long {
        val current = get(artifact())
        val reusable = current.status == OK && same(schema, current.body)
        return if (reusable) globalIdOf(metaBody) else addVersion(schema)
    }

    private fun create(schema: String): Long {
        val created = post(
            "${baseUrl.trimEnd('/')}/groups/$group/artifacts",
            schema,
            contentType = AVRO_TYPE,
            artifact = true,
        )
        if (created.status != CREATED && created.status != OK) {
            error("registro não criou o artifact (${created.status})")
        }
        val rule = post(
            "${artifact()}/rules",
            RULE_BODY,
            contentType = JSON_TYPE,
            artifact = false,
        )
        if (rule.status != CREATED && rule.status != OK && rule.status != CONFLICT) {
            error("registro não gravou a regra BACKWARD (${rule.status})")
        }
        return globalIdOf(created.body)
    }

    private fun addVersion(schema: String): Long {
        val added = post("${artifact()}/versions", schema, contentType = AVRO_TYPE, artifact = false)
        if (added.status == CONFLICT) {
            throw IncompatibleSchema("BACKWARD recusou a versão")
        }
        if (added.status != OK && added.status != CREATED) {
            error("registro não versionou o schema (${added.status})")
        }
        return globalIdOf(added.body)
    }

    private fun same(left: String, right: String): Boolean {
        val parsedLeft = runCatching { Schema.Parser().parse(left) }.getOrNull()
        val parsedRight = runCatching { Schema.Parser().parse(right) }.getOrNull()
        return parsedLeft != null && parsedRight != null && parsedLeft.toString() == parsedRight.toString()
    }

    private fun globalIdOf(body: String): Long = json.readTree(body).path("globalId").asLong().also {
        require(it > 0) { "globalId ausente" }
    }

    private fun artifact(): String =
        "${baseUrl.trimEnd('/')}/groups/$group/artifacts/$artifactId"

    private fun get(url: String): Call {
        val request = HttpRequest.newBuilder(URI.create(url)).timeout(readTimeout).GET().build()
        return send(request)
    }

    private fun post(url: String, body: String, contentType: String, artifact: Boolean): Call {
        val builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(readTimeout)
            .header("Content-Type", contentType)
            .POST(HttpRequest.BodyPublishers.ofString(body))
        if (artifact) {
            builder.header("X-Registry-ArtifactId", artifactId)
            builder.header("X-Registry-ArtifactType", "AVRO")
        }
        return send(builder.build())
    }

    private fun send(request: HttpRequest): Call {
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        return Call(response.statusCode(), response.body())
    }

    private data class Call(val status: Int, val body: String)

    companion object {
        const val GROUP = "default"
        const val ARTIFACT = "com.bonespirito.customers.result.CustomerEnrichmentResult"
        private const val OK = 200
        private const val CREATED = 201
        private const val NOT_FOUND = 404
        private const val CONFLICT = 409
        private const val AVRO_TYPE = "application/json; artifactType=AVRO"
        private const val JSON_TYPE = "application/json"
        private const val RULE_BODY = """{"type":"COMPATIBILITY","config":"BACKWARD"}"""
        internal val CONNECT: Duration = Duration.ofSeconds(2)
        internal val READ: Duration = Duration.ofSeconds(2)
    }
}
