package com.bonespirito.customers.infra.registry

/** Resolve o id global do schema e registra a versão se ela ainda não existe. */
fun interface SchemaCatalog {
    fun globalId(schema: String): Long
}

/** O registro recusou a versão pela regra BACKWARD. */
class IncompatibleSchema(message: String) : RuntimeException(message)
