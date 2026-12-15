package com.bonespirito.customers.infra.avro

import org.apache.avro.Schema
import org.apache.avro.generic.GenericDatumReader
import org.apache.avro.generic.GenericDatumWriter
import org.apache.avro.generic.GenericRecord
import org.apache.avro.io.DecoderFactory
import org.apache.avro.io.EncoderFactory
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Formato que o decoder do DE-5 lê: byte mágico 0, id global em 8 bytes, Avro.
 * Sem a biblioteca de serde do Apicurio.
 */
object AvroWire {
    const val MAGIC: Byte = 0
    const val HEADER = 9

    fun encode(schema: Schema, record: GenericRecord, globalId: Long): ByteArray {
        val body = ByteArrayOutputStream()
        val encoder = EncoderFactory.get().binaryEncoder(body, null)
        GenericDatumWriter<GenericRecord>(schema).write(record, encoder)
        encoder.flush()
        val out = ByteArrayOutputStream()
        out.write(MAGIC.toInt())
        out.write(ByteBuffer.allocate(LONG_BYTES).putLong(globalId).array())
        out.write(body.toByteArray())
        return out.toByteArray()
    }

    fun globalId(payload: ByteArray): Long {
        require(payload.size >= HEADER && payload[0] == MAGIC) { "prefixo ausente" }
        return ByteBuffer.wrap(payload, 1, LONG_BYTES).long
    }

    fun decode(schema: Schema, payload: ByteArray): GenericRecord {
        val body = payload.copyOfRange(HEADER, payload.size)
        return GenericDatumReader<GenericRecord>(schema).read(null, DecoderFactory.get().binaryDecoder(body, null))
    }

    private const val LONG_BYTES = 8
}
