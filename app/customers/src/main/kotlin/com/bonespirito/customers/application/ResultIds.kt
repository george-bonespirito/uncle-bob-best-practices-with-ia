package com.bonespirito.customers.application

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/**
 * `resultId` = UUIDv5 de `<workflowTaskId>:<attempt>`.
 * O namespace é fixo para os três MS da Data Enrichment (DE-6b e DE-6c copiam este valor).
 */
class ResultIds(
    private val namespace: UUID = NAMESPACE,
) {
    fun of(workflowTaskId: String, attempt: Int): UUID = uuidV5(namespace, "$workflowTaskId:$attempt")

    companion object {
        val NAMESPACE: UUID = UUID.fromString("a3f1c2d4-6b7e-4f89-9a01-2c3d4e5f6071")
    }
}

internal fun uuidV5(namespace: UUID, name: String): UUID {
    val digest = MessageDigest.getInstance("SHA-1")
    val namespaceBytes = ByteBuffer.allocate(UUID_BYTES)
    namespaceBytes.putLong(namespace.mostSignificantBits)
    namespaceBytes.putLong(namespace.leastSignificantBits)
    digest.update(namespaceBytes.array())
    digest.update(name.toByteArray(Charsets.UTF_8))
    val hash = digest.digest()
    hash[VERSION_INDEX] = (hash[VERSION_INDEX].toInt() and VERSION_MASK or VERSION_5).toByte()
    hash[VARIANT_INDEX] = (hash[VARIANT_INDEX].toInt() and VARIANT_MASK or VARIANT).toByte()
    val out = ByteBuffer.wrap(hash)
    return UUID(out.long, out.long)
}

private const val UUID_BYTES = 16
private const val VERSION_INDEX = 6
private const val VARIANT_INDEX = 8
private const val VERSION_MASK = 0x0f
private const val VERSION_5 = 0x50
private const val VARIANT_MASK = 0x3f
private const val VARIANT = 0x80
