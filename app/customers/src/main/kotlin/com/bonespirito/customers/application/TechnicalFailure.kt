package com.bonespirito.customers.application

/** Banco, Kafka ou registro fora. Não é Customer Not Found. */
class TechnicalFailure(cause: Throwable) : RuntimeException(cause)
