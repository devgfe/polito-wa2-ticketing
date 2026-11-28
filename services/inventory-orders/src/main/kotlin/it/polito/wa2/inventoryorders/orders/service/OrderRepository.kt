package it.polito.wa2.inventoryorders.orders.service

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SessionRef
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderCursor
import it.polito.wa2.inventoryorders.orders.domain.OrderDraft
import java.time.Duration
import java.util.UUID

/** An order found through its Idempotency-Key, with the hash of the request that created it (ADR-0005). */
data class KeyedOrder(val requestHash: String, val order: Order)

/** How many rows a query reads: at least 1. */
data class MaxRows(val value: Int) {
    init { require(value >= 1) { "a query reads at least one row" } }
}

/** Port on the tables orders, order_item and idempotency_key. */
interface OrderRepository {

    /** The order created with this key by this customer; null if the key was never used (or expired and deleted). */
    fun findByIdempotencyKey(customer: CustomerId, key: UUID): KeyedOrder?
        
    /** Whether the seat is in a PENDING or PAID order; call it after locking the seat, so a parallel order is seen. */
    fun isInOpenOrder(session: SessionRef, seat: SeatRef): Boolean
    
    /**
     * Saves a new order, its items and its Idempotency-Key, valid for `keyTtl` from the order (ADR-0005),
     * and returns the saved order, with its id and in state PENDING.
     * Throws DataIntegrityViolationException, inside this call, if the customer has already used the key.
     */
    fun create(draft: OrderDraft, key: UUID, requestHash: String, keyTtl: Duration): Order

    /** The orders of the customer, newest first, after the cursor (null: the first page), at most `maxRows`. */
    fun page(customer: CustomerId, after: OrderCursor?, maxRows: MaxRows): List<Order>
}