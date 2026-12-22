package com.bonespirito.products.application

/** Banco, Kafka ou registro fora. Não é Product Not Found. */
class TechnicalFailure(cause: Throwable) : RuntimeException(cause)
