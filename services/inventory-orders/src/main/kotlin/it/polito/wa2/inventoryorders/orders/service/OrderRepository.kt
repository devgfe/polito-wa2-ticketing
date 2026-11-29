package it.polito.wa2.inventoryorders.orders.service

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SessionRef
import it.polito.wa2.inventoryorders.orders.domain.IdempotencyKey
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderDraft
import it.polito.wa2.inventoryorders.orders.domain.RequestHash
import java.time.Instant

/** An order found by its Idempotency-Key, with the hash of the request that created it (ADR-0005). */
data class KeyedOrder(val requestHash: RequestHash, val order: Order)

/** How many rows a query reads: at least 1. */
data class MaxRows(val value: Int) {
    init { require(value >= 1) { "a query reads at least one row" } }
    override fun toString() = value.toString()
}

/** Port on the tables orders, order_item and idempotency_key. */
interface OrderRepository {
    
    /**
     * Makes the other requests of this customer wait until the end of the transaction,
     * so that two of them never create an order at the same time (ADR-0005).
     */
    fun lockCustomer(customer: CustomerId)

    /** The order created by this customer with this key; null if the key was never used. */
    fun findByIdempotencyKey(customer: CustomerId, key: IdempotencyKey): KeyedOrder?

    /** Whether the seat is in a PENDING or PAID order. Call it after locking the seat. */
    fun isInOpenOrder(session: SessionRef, seat: SeatRef): Boolean

    /** Saves a new PENDING order, its items and its Idempotency-Key, valid until keyExpiresAt (ADR-0005). */
    fun create(draft: OrderDraft, key: IdempotencyKey, requestHash: RequestHash, keyExpiresAt: Instant): Order

    /** The orders of the customer, newest first, after the cursor (null: from the first), at most maxRows. */
    fun page(customer: CustomerId, after: OrderCursor?, maxRows: MaxRows): List<Order>
}