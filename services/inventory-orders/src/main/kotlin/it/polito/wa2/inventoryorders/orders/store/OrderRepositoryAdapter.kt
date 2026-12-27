package it.polito.wa2.inventoryorders.orders.store

import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.domain.SessionRef
import it.polito.wa2.inventoryorders.observability.CORRELATION_ID_KEY
import it.polito.wa2.inventoryorders.orders.domain.CancellationReason
import it.polito.wa2.inventoryorders.orders.domain.FailureReason
import it.polito.wa2.inventoryorders.orders.domain.IdempotencyKey
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderDraft
import it.polito.wa2.inventoryorders.orders.domain.OrderId
import it.polito.wa2.inventoryorders.orders.domain.RequestHash
import it.polito.wa2.inventoryorders.orders.domain.SagaState
import it.polito.wa2.inventoryorders.orders.service.KeyedOrder
import it.polito.wa2.inventoryorders.orders.service.MaxRows
import it.polito.wa2.inventoryorders.orders.service.OrderCursor
import it.polito.wa2.inventoryorders.orders.service.OrderRepository
import it.polito.wa2.inventoryorders.orders.service.SagaOrder
import jakarta.persistence.EntityManager
import org.slf4j.MDC
import org.springframework.data.domain.Limit
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

/** Adapter of OrderRepository on PostgreSQL, with JPA (ADR-0002). The conversions are in OrderEntity.kt. */
@Repository
class OrderRepositoryAdapter(
    private val orders: OrderJpaRepository,
    private val items: OrderItemJpaRepository,
    private val keys: IdempotencyKeyJpaRepository,
    private val em: EntityManager,
) : OrderRepository {
    override fun findByIdempotencyKey(
        customer: CustomerId,
        key: IdempotencyKey,
    ): KeyedOrder? {
        val saved = keys.findByIdOrNull(IdempotencyKeyId(customer.value, key.value)) ?: return null
        val order =
            findById(OrderId(saved.orderId))
                ?: error("order ${saved.orderId} of an Idempotency-Key not found") // the foreign key forbids it
        return KeyedOrder(RequestHash(saved.requestHash), order)
    }

    override fun findById(id: OrderId): Order? {
        val order = orders.findByIdOrNull(id.value) ?: return null
        return order.toOrder(items.findByOrderIds(listOf(id.value)))
    }

    override fun findByIdForUpdate(id: OrderId): SagaOrder? {
        val order = orders.findByIdForUpdate(id.value) ?: return null
        val domain = order.toOrder(items.findByOrderIds(listOf(id.value)))
        return SagaOrder(domain, order.correlationId ?: UUID.randomUUID())
    }

    override fun claimExpiredSagaOrders(
        now: Instant,
        max: Int,
    ): List<OrderId> = orders.claimExpiredSagaIds(now, max).map(::OrderId)

    override fun create(
        draft: OrderDraft,
        key: IdempotencyKey,
        requestHash: RequestHash,
        keyExpiresAt: Instant,
        sagaDeadline: Instant?,
    ): Order {
        val event =
            em.find(EventEntity::class.java, draft.session.eventId.value)
                ?: error("event ${draft.session.eventId} not found")
        val order =
            draft.toEntity(event.currency).apply {
                this.sagaDeadline = sagaDeadline
                this.correlationId = MDC.get(CORRELATION_ID_KEY)?.let(UUID::fromString) ?: UUID.randomUUID()
            }
        em.persist(order) // the INSERT runs now and sets the id
        val orderId = order.requireId()

        val rows = draft.items.map { it.toEntity(orderId, draft.session, event.venueId) }
        rows.forEach { em.persist(it) }
        em.persist(
            IdempotencyKeyEntity(
                id = IdempotencyKeyId(draft.customer.value, key.value),
                orderId = orderId,
                requestHash = requestHash.value,
                expiresAt = keyExpiresAt,
            ),
        )
        return order.toOrder(rows)
    }

    override fun page(
        customer: CustomerId,
        after: OrderCursor?,
        maxRows: MaxRows,
    ): List<Order> {
        val limit = Limit.of(maxRows.value)
        val rows =
            if (after == null) {
                orders.firstPage(customer.value, limit)
            } else {
                orders.pageAfter(customer.value, after.orderedAt, after.id.value, limit)
            }
        if (rows.isEmpty()) return emptyList() // no orders: no query for the items
        val itemsByOrder = items.findByOrderIds(rows.map { it.requireId() }).groupBy { it.id.orderId }
        return rows.map { it.toOrder(itemsByOrder[it.requireId()].orEmpty()) }
    }

    /**
     * Changes the managed entity: dirty checking writes it at the commit. The order was read in the same
     * transaction, so findByIdOrNull finds it in the persistence context, without a query.
     */
    override fun markCancelled(
        id: OrderId,
        cancelledAt: Instant,
        reason: CancellationReason,
    ) {
        val order = orders.findByIdOrNull(id.value) ?: error("order $id not found")
        order.status = "CANCELLED"
        order.cancelledAt = cancelledAt
        order.cancellationReason = reason.value
    }

    /** starts_at is the local time of the venue: AT TIME ZONE turns it into an instant, as for the sales of the seats. */
    override fun sessionStartsAt(session: SessionRef): Instant? =
        em
            .createNativeQuery(
                """
            SELECT s.starts_at AT TIME ZONE v.time_zone
            FROM session s
            JOIN event e ON e.id = s.event_id
            JOIN venue v ON v.id = e.venue_id
            WHERE s.event_id = :eventId AND s.id = :sessionId
            """,
                Instant::class.java,
            ).setParameter("eventId", session.eventId.value)
            .setParameter("sessionId", session.sessionId.value)
            .resultList
            .firstOrNull() as Instant?

    /** A batch claimed with SKIP LOCKED and deleted in the same statement, on the index idempotency_key_expiring. */
    override fun deleteExpiredKeys(
        now: Instant,
        max: Int,
    ): Int =
        em
            .createNativeQuery(
                """
            DELETE FROM idempotency_key
            WHERE (customer_id, key) IN (
                SELECT customer_id, key
                FROM idempotency_key
                WHERE expires_at <= :now
                ORDER BY expires_at, customer_id, key
                LIMIT :max
                FOR UPDATE SKIP LOCKED
            )
            """,
            ).setParameter("now", now)
            .setParameter("max", max)
            .executeUpdate()

    override fun storePaymentLink(
        id: OrderId,
        paymentUrl: String,
    ) {
        val order = orders.findByIdOrNull(id.value) ?: error("order $id not found")
        if (order.sagaState == SagaState.CREATED.name) {
            order.paymentUrl = paymentUrl
            order.sagaState = SagaState.PENDING_PAYMENT.name
        }
    }

    override fun updateSagaState(
        id: OrderId,
        state: SagaState,
        deadline: Instant?,
        attempts: Int,
    ) {
        val order = orders.findByIdOrNull(id.value) ?: error("order $id not found")
        order.sagaState = state.name
        order.sagaDeadline = deadline
        order.sagaAttempts = attempts
    }

    override fun markConfirmed(
        id: OrderId,
        deadline: Instant,
        attempts: Int,
    ) {
        val order = orders.findByIdOrNull(id.value) ?: error("order $id not found")
        order.sagaState = SagaState.CONFIRMED.name
        order.sagaDeadline = deadline
        order.sagaAttempts = attempts
    }

    override fun markPaid(
        id: OrderId,
        paidAt: Instant,
    ) {
        val order = orders.findByIdOrNull(id.value) ?: error("order $id not found")
        order.status = "PAID"
        order.paidAt = paidAt
        order.paymentUrl = null
        order.sagaState = SagaState.COMPLETED.name
        order.sagaDeadline = null
        order.sagaAttempts = 0
    }

    override fun markCompensating(
        id: OrderId,
        failedAt: Instant,
        reason: FailureReason,
        deadline: Instant,
        attempts: Int,
    ) {
        val order = orders.findByIdOrNull(id.value) ?: error("order $id not found")
        if (order.status != "FAILED") {
            order.status = "FAILED"
            order.failedAt = failedAt
            order.failureReason = reason.name
            order.paymentUrl = null
        }
        order.sagaState = SagaState.COMPENSATING.name
        order.sagaDeadline = deadline
        order.sagaAttempts = attempts
    }

    override fun markFailed(
        id: OrderId,
        failedAt: Instant,
        reason: FailureReason,
    ) {
        val order = orders.findByIdOrNull(id.value) ?: error("order $id not found")
        if (order.status != "FAILED") {
            order.status = "FAILED"
            order.failedAt = failedAt
            order.failureReason = reason.name
            order.paymentUrl = null
        }
        order.sagaState = SagaState.FAILED.name
        order.sagaDeadline = null
        order.sagaAttempts = 0
    }

    override fun countBySagaState(): Map<SagaState, Long> =
        orders.countGroupedBySagaState().associate { row ->
            SagaState.valueOf(row[0] as String) to (row[1] as Number).toLong()
        }

    override fun oldestUnfinishedOrderedAt(): Instant? = orders.oldestUnfinishedOrderedAt()
}
