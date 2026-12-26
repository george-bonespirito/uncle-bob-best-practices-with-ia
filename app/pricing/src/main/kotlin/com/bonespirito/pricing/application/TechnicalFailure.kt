package com.bonespirito.pricing.application

/** Banco, Kafka ou registro fora. Não é Price Not Found. */
class TechnicalFailure(cause: Throwable) : RuntimeException(cause)
