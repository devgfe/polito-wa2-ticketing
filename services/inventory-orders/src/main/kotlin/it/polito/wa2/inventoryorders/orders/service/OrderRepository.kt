package it.polito.wa2.inventoryorders.orders.service

import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.domain.SessionRef
import it.polito.wa2.inventoryorders.orders.domain.CancellationReason
import it.polito.wa2.inventoryorders.orders.domain.IdempotencyKey
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderDraft
import it.polito.wa2.inventoryorders.orders.domain.OrderId
import it.polito.wa2.inventoryorders.orders.domain.RequestHash
import java.time.Instant

/** An order found by its Idempotency-Key, with the hash of the request that created it (ADR-0005). */
data class KeyedOrder(
    val requestHash: RequestHash,
    val order: Order,
)

/** How many rows a query reads: at least 1. */
data class MaxRows(
    val value: Int,
) {
    init {
        require(value >= 1) { "a query reads at least one row" }
    }

    override fun toString() = value.toString()
}

/** Port on the tables orders, order_item and idempotency_key, and on the read-only copies of the catalogue. */
interface OrderRepository {
    /** The order created by this customer with this key; null if the key was never used. */
    fun findByIdempotencyKey(
        customer: CustomerId,
        key: IdempotencyKey,
    ): KeyedOrder?

    /** The order with this id, of any customer; null if it does not exist. */
    fun findById(id: OrderId): Order?

    /** Saves a new PENDING order, its items and its Idempotency-Key, valid until keyExpiresAt (ADR-0005). */
    fun create(
        draft: OrderDraft,
        key: IdempotencyKey,
        requestHash: RequestHash,
        keyExpiresAt: Instant,
    ): Order

    /** The orders of the customer, newest first, after the cursor (null: from the first), at most maxRows. */
    fun page(
        customer: CustomerId,
        after: OrderCursor?,
        maxRows: MaxRows,
    ): List<Order>

    /** Saves a PAID order as CANCELLED at cancelledAt, with the reason of the customer (ADR-0005). */
    fun markCancelled(
        id: OrderId,
        cancelledAt: Instant,
        reason: CancellationReason,
    )

    /** When the session starts; null if the session does not exist. */
    fun sessionStartsAt(session: SessionRef): Instant?
        
    /**
     * Deletes at most max Idempotency-Keys expired at now, skipping the rows locked by other transactions
     * (ADR-0005); returns how many.
     */
    fun deleteExpiredKeys(
        now: Instant,
        max: Int,
    ): Int
}
