package it.polito.wa2.inventoryorders.orders.service

import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.domain.SessionRef
import it.polito.wa2.inventoryorders.orders.domain.CancellationReason
import it.polito.wa2.inventoryorders.orders.domain.FailureReason
import it.polito.wa2.inventoryorders.orders.domain.IdempotencyKey
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderDraft
import it.polito.wa2.inventoryorders.orders.domain.OrderId
import it.polito.wa2.inventoryorders.orders.domain.RequestHash
import it.polito.wa2.inventoryorders.orders.domain.SagaState
import java.time.Instant
import java.util.UUID

/** An order loaded for saga processing, together with the correlation id stored on creation (ADR-0009, ADR-0010). */
data class SagaOrder(
    val order: Order,
    val correlationId: UUID,
)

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

    /** Locks and loads the order for a saga transition (ADR-0010); null if it does not exist. */
    fun findByIdForUpdate(id: OrderId): SagaOrder?

    /** Claims at most [max] non-final orders whose saga deadline has passed at [now] (ADR-0010). */
    fun claimExpiredSagaOrders(
        now: Instant,
        max: Int,
    ): List<OrderId>

    /** Saves a new PENDING order, its items and its Idempotency-Key, valid until keyExpiresAt (ADR-0005). */
    fun create(
        draft: OrderDraft,
        key: IdempotencyKey,
        requestHash: RequestHash,
        keyExpiresAt: Instant,
        sagaDeadline: Instant? = null,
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

    /**
     * Stores the link of the payment created by createPayment, and moves the order from CREATED to
     * PENDING_PAYMENT (ADR-0010, §createOrder step 3). The order must still be CREATED.
     */
    fun storePaymentLink(
        id: OrderId,
        paymentUrl: String,
    )

    /**
     * Changes the saga state of an order to [state] (ADR-0010): the state, the deadline, the
     * attempts and the status of the order are updated in one transaction. The order must be
     * found; changes the managed entity via dirty checking.
     */
    fun updateSagaState(
        id: OrderId,
        state: SagaState,
        deadline: Instant?,
        attempts: Int,
    )

    /** Moves a PENDING order to CONFIRMED waiting for payment.captured (ADR-0010). */
    fun markConfirmed(
        id: OrderId,
        deadline: Instant,
        attempts: Int,
    )

    /** Moves a CONFIRMED order to PAID / COMPLETED (ADR-0010). */
    fun markPaid(
        id: OrderId,
        paidAt: Instant,
    )

    /** Moves an order to FAILED / COMPENSATING waiting for payment.voided (ADR-0010). */
    fun markCompensating(
        id: OrderId,
        failedAt: Instant,
        reason: FailureReason,
        deadline: Instant,
        attempts: Int,
    )

    /** Moves an order to the final FAILED state (ADR-0010). Keeps an existing failure timestamp/reason if already FAILED. */
    fun markFailed(
        id: OrderId,
        failedAt: Instant,
        reason: FailureReason,
    )

    /** Number of orders currently in each saga state (ADR-0010 observability). */
    fun countBySagaState(): Map<SagaState, Long>

    /** Creation instant of the oldest order not in COMPLETED or FAILED; null if none (ADR-0010 observability). */
    fun oldestUnfinishedOrderedAt(): Instant?
}
