package com.bonespirito.order.domain

enum class FulfillmentStatus {
    FULFILLED,
    NOT_FULFILLED,
}

/** Motivo de um item NOT_FULFILLED. Hoje só produto inativo (ADR order/0012). */
enum class NotFulfilledReason {
    PRODUCT_INACTIVE,
}
