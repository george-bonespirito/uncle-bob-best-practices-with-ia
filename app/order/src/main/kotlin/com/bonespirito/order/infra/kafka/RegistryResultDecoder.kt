package com.bonespirito.order.infra.kafka

import org.apache.avro.Schema
import org.apache.avro.generic.GenericDatumReader
import org.apache.avro.generic.GenericRecord
import org.apache.avro.io.DecoderFactory
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** De onde sai o schema Avro. O teste usa memória; a produção consulta o Apicurio. */
fun interface SchemaSource {
    fun schema(globalId: Long): String
}

/**
 * Prefixo do Apicurio com o id no payload: byte mágico 0 e o id global
 * em 8 bytes. O restante é o Avro. O registry real entra no DE-7.
 */
class RegistryResultDecoder(
    private val schemas: SchemaSource,
) : ResultDecoder {
    override fun decode(topic: String, payload: ByteArray): GenericRecord {
        val (id, body) = header(payload)
        val text = schemas.schema(id)
        val schema = runCatching { Schema.Parser().parse(text) }
            .getOrElse { throw ResultDeserializationException("schema", it) }
        val decoded = runCatching {
            GenericDatumReader<GenericRecord>(schema).read(null, DecoderFactory.get().binaryDecoder(body, null))
        }
        return decoded.getOrElse { throw ResultDeserializationException("avro", it) }
    }

    private fun header(payload: ByteArray): Pair<Long, ByteArray> {
        if (payload.size < HEADER || payload[0] != MAGIC) {
            throw ResultDeserializationException("prefixo")
        }
        val id = ByteBuffer.wrap(payload, 1, LONG_BYTES).long
        return id to payload.copyOfRange(HEADER, payload.size)
    }

    private companion object {
        const val MAGIC = 0.toByte()
        const val LONG_BYTES = 8
        const val HEADER = 9
    }
}

interface ResultDecoder {
    fun decode(topic: String, payload: ByteArray): GenericRecord
}

/** Registry do teste. Não consulta rede. */
class MemorySchemaSource : SchemaSource {
    private val schemas = ConcurrentHashMap<Long, String>()
    private val failure = AtomicReference<(() -> Throwable)?>()
    private val lookups = AtomicInteger()

    fun register(globalId: Long, schema: Schema) {
        schemas[globalId] = schema.toString()
    }

    fun failAlways(factory: () -> Throwable) {
        failure.set(factory)
    }

    fun reset() {
        failure.set(null)
        lookups.set(0)
    }

    fun lookups(): Int = lookups.get()

    override fun schema(globalId: Long): String {
        lookups.incrementAndGet()
        failure.get()?.let { throw it() }
        return schemas[globalId] ?: throw ResultDeserializationException("schema")
    }
}
