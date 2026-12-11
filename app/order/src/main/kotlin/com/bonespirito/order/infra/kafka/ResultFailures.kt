package com.bonespirito.order.infra.kafka

import java.util.UUID

/** O Apicurio não respondeu a tempo. É a exceção transitória da ADR order/0007. */
class SchemaLookupTimeoutException(cause: Throwable) : RuntimeException(cause)

/** O bytes não viram um resultado. Permanente: vai ao DLT sem retry. */
class ResultDeserializationException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** A chave não está em `orders`. Permanente: vai ao DLT, sem linha na staging. */
class UnknownOrderForResult(val orderId: UUID) : RuntimeException()

internal fun dltReason(error: Throwable): String {
    var current: Throwable? = error
    var reason: String? = null
    while (current != null && reason == null) {
        reason = when (current) {
            is ResultDeserializationException -> "deserializacao"
            is UnknownOrderForResult -> "orderId"
            else -> null
        }
        current = current.cause
    }
    return reason ?: error.javaClass.simpleName
}

internal fun deserialization(error: Throwable): Boolean {
    var current: Throwable? = error
    while (current != null) {
        if (current is ResultDeserializationException) {
            return true
        }
        current = current.cause
    }
    return false
}
