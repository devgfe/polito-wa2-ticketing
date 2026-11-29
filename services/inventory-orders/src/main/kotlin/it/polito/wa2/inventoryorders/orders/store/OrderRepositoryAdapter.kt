package it.polito.wa2.inventoryorders.orders.store

import it.polito.wa2.inventoryorders.common.Cents
import it.polito.wa2.inventoryorders.common.CurrencyCode
import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.EventId
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SessionId
import it.polito.wa2.inventoryorders.common.SessionRef
import it.polito.wa2.inventoryorders.orders.domain.Email
import it.polito.wa2.inventoryorders.orders.domain.FailureReason
import it.polito.wa2.inventoryorders.orders.domain.Holder
import it.polito.wa2.inventoryorders.orders.domain.IdempotencyKey
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderDraft
import it.polito.wa2.inventoryorders.orders.domain.OrderId
import it.polito.wa2.inventoryorders.orders.domain.OrderItem
import it.polito.wa2.inventoryorders.orders.domain.OrderState
import it.polito.wa2.inventoryorders.orders.domain.RequestHash
import it.polito.wa2.inventoryorders.orders.service.KeyedOrder
import it.polito.wa2.inventoryorders.orders.service.MaxRows
import it.polito.wa2.inventoryorders.orders.service.OrderCursor
import it.polito.wa2.inventoryorders.orders.service.OrderRepository
import jakarta.persistence.EntityManager
import org.springframework.data.domain.Limit
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Repository
import java.time.Instant

/** Adapter of OrderRepository on PostgreSQL, with JPA (ADR-0002). */
@Repository
class OrderRepositoryAdapter(
    private val orders: OrderJpaRepository,
    private val items: OrderItemJpaRepository,
    private val keys: IdempotencyKeyJpaRepository,
    private val em: EntityManager,
) : OrderRepository {
    
    /** The same advisory lock as the holds: PostgreSQL releases it by itself at commit or rollback. */
    override fun lockCustomer(customer: CustomerId) {
        em.createNativeQuery("SELECT 1 FROM pg_advisory_xact_lock(hashtext(:customer))")
            .setParameter("customer", customer.value.toString())
            .singleResult
    }

    override fun findByIdempotencyKey(customer: CustomerId, key: IdempotencyKey): KeyedOrder? {
        val saved = keys.findByIdOrNull(IdempotencyKeyId(customer.value, key.value)) ?: return null
        val order = orders.findByIdOrNull(saved.orderId)
            ?: error("order ${saved.orderId} of an Idempotency-Key not found")   // the foreign key forbids it
        return KeyedOrder(RequestHash(saved.requestHash), order.toOrder(items.findByOrderIds(listOf(saved.orderId))))
    }

    override fun isInOpenOrder(session: SessionRef, seat: SeatRef): Boolean =
        items.countInOpenOrders(
            session.eventId.value, session.sessionId.value, seat.sectorId, seat.row, seat.number,
        ) > 0

    override fun create(draft: OrderDraft, key: IdempotencyKey, requestHash: RequestHash, keyExpiresAt: Instant): Order {
        val event = em.find(EventEntity::class.java, draft.session.eventId.value)
            ?: error("event ${draft.session.eventId} not found")
        val order = OrderEntity(
            eventId = draft.session.eventId.value,
            sessionId = draft.session.sessionId.value,
            customerId = draft.customer.value,
            customerEmail = draft.customerEmail.value,
            currency = event.currency,
            orderedAt = draft.orderedAt,
            status = "PENDING",
        )
        em.persist(order) // the INSERT runs now and sets the id
        val orderId = order.requireId()

        val rows = draft.items.map {
            OrderItemEntity(
                id = OrderItemId(
                    orderId, draft.session.eventId.value, draft.session.sessionId.value, event.venueId,
                    it.seat.sectorId, it.seat.row, it.seat.number,
                ),
                holderFirstName = it.holder.firstName,
                holderLastName = it.holder.lastName,
                price = it.price.value,
            )
        }
        rows.forEach { em.persist(it) }
        em.persist(
            IdempotencyKeyEntity(
                id = IdempotencyKeyId(draft.customer.value, key.value),
                orderId = orderId,
                requestHash = requestHash.value,
                expiresAt = keyExpiresAt,
            )
        )
        return order.toOrder(rows)
    }

    override fun page(customer: CustomerId, after: OrderCursor?, maxRows: MaxRows): List<Order> {
        val limit = Limit.of(maxRows.value)
        val rows =
            if (after == null) orders.firstPage(customer.value, limit)
            else orders.pageAfter(customer.value, after.orderedAt, after.id.value, limit)
        if (rows.isEmpty()) return emptyList()  // no orders: no query for the items
        val itemsByOrder = items.findByOrderIds(rows.map { it.requireId() }).groupBy { it.id.orderId }
        return rows.map { it.toOrder(itemsByOrder[it.requireId()].orEmpty()) }
    }

    /** A saved or loaded order always has an id. */
    private fun OrderEntity.requireId(): Long = checkNotNull(id) { "order without id: not saved yet" }

    /** A column that the CHECKs of the table guarantee for the current status. */
    private fun <T : Any> OrderEntity.column(value: T?, name: String): T =
        checkNotNull(value) { "order $id is $status without $name" }

    private fun OrderEntity.toOrder(itemRows: List<OrderItemEntity>) = Order(
        id = OrderId(requireId()),
        session = SessionRef(EventId(eventId), SessionId(sessionId)),
        customer = CustomerId(customerId),
        customerEmail = Email(customerEmail),
        currency = CurrencyCode(currency),
        orderedAt = orderedAt,
        items = itemRows.map { it.toOrderItem() }.sortedBy { it.seat },
        state = toState(),
    )

    private fun OrderEntity.toState(): OrderState = when (status) {
        "PENDING" -> OrderState.Pending(payerActionUrl)
        "PAID" -> OrderState.Paid(column(paidAt, "paid_at"))
        "FAILED" -> OrderState.Failed(
            column(failedAt, "failed_at"),
            FailureReason.valueOf(column(failureReason, "failure_reason")),
        )
        "CANCELLED" -> OrderState.Cancelled(
            column(paidAt, "paid_at"),
            column(cancelledAt, "cancelled_at"),
            column(cancellationReason, "cancellation_reason"),
        )
        else -> error("unknown order status: $status")
    }

    private fun OrderItemEntity.toOrderItem() = OrderItem(
        seat = SeatRef(id.sectorId, id.row, id.number),
        holder = Holder(holderFirstName, holderLastName),
        price = Cents(price),
    )
}