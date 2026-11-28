package it.polito.wa2.inventoryorders.orders.store

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SessionRef
import it.polito.wa2.inventoryorders.orders.domain.Cents
import it.polito.wa2.inventoryorders.orders.domain.CurrencyCode
import it.polito.wa2.inventoryorders.orders.domain.Email
import it.polito.wa2.inventoryorders.orders.domain.FailureReason
import it.polito.wa2.inventoryorders.orders.domain.Holder
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderCursor
import it.polito.wa2.inventoryorders.orders.domain.OrderDraft
import it.polito.wa2.inventoryorders.orders.domain.OrderItem
import it.polito.wa2.inventoryorders.orders.domain.OrderState
import it.polito.wa2.inventoryorders.orders.service.KeyedOrder
import it.polito.wa2.inventoryorders.orders.service.MaxRows
import it.polito.wa2.inventoryorders.orders.service.OrderRepository
import jakarta.persistence.EntityManager
import org.springframework.data.domain.Limit
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Repository
import java.time.Duration
import java.util.UUID

/** Adapter of OrderRepository on PostgreSQL with JPA (ADR-0002). */
@Repository
class OrderRepositoryAdapter(
    private val orders: OrderJpaRepository,
    private val items: OrderItemJpaRepository,
    private val keys: IdempotencyKeyJpaRepository,
    private val em: EntityManager,
) : OrderRepository {

    override fun findByIdempotencyKey(customer: CustomerId, key: UUID): KeyedOrder? {
        val saved = keys.findByIdOrNull(IdempotencyKeyId(customer.value, key)) ?: return null
        val order = orders.findByIdOrNull(saved.orderId)
            ?: error("order ${saved.orderId} of an Idempotency-Key not found")   // the foreign key forbids it
        return KeyedOrder(saved.requestHash, order.toOrder(items.findByOrderIds(listOf(saved.orderId))))
    }
    
    override fun isInOpenOrder(session: SessionRef, seat: SeatRef): Boolean =
        items.countInOpenOrders(session.eventId, session.sessionId, seat.sectorId, seat.row, seat.number) > 0

    override fun create(draft: OrderDraft, key: UUID, requestHash: String, keyTtl: Duration): Order {
        val event = em.find(EventEntity::class.java, draft.session.eventId)
            ?: error("event ${draft.session.eventId} not found")
        val order = OrderEntity(
            eventId = draft.session.eventId,
            sessionId = draft.session.sessionId,
            customerId = draft.customer.value,
            customerEmail = draft.customerEmail.value,
            currency = event.currency,
            orderedAt = draft.orderedAt,
            status = "PENDING",
        )
        em.persist(order) // the INSERT runs now and sets order.id
        val orderId = order.id!!

        val rows = draft.items.map {
            OrderItemEntity(
                id = OrderItemId(
                    orderId, draft.session.eventId, draft.session.sessionId, event.venueId,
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
                id = IdempotencyKeyId(draft.customer.value, key),
                orderId = orderId,
                requestHash = requestHash,
                expiresAt = draft.orderedAt.plus(keyTtl),
            )
        )
        em.flush() // a key already used fails here, inside this call
        return order.toOrder(rows)
    }

    override fun page(customer: CustomerId, after: OrderCursor?, maxRows: MaxRows): List<Order> {
        val limit = Limit.of(maxRows.value)
        val rows =
            if (after == null) orders.firstPage(customer.value, limit)
            else orders.pageAfter(customer.value, after.orderedAt, after.id, limit)
        if (rows.isEmpty()) return emptyList()                  // no orders: no query for the items
        val itemsByOrder = items.findByOrderIds(rows.map { it.id!! }).groupBy { it.id.orderId }
        return rows.map { it.toOrder(itemsByOrder[it.id!!].orEmpty()) }
    }

    private fun OrderEntity.toOrder(itemRows: List<OrderItemEntity>) = Order(
        id = id!!,
        session = SessionRef(eventId, sessionId),
        customer = CustomerId(customerId),
        customerEmail = Email(customerEmail),
        currency = CurrencyCode(currency),
        orderedAt = orderedAt,
        items = itemRows
            .map { it.toOrderItem() }
            .sortedWith(compareBy({ it.seat.sectorId }, { it.seat.row }, { it.seat.number })),
        state = toState(),
    )

    // The CHECKs of V1 guarantee the columns of each status: no !! can fail on a row of the database
    private fun OrderEntity.toState(): OrderState = when (status) {
        "PENDING" -> OrderState.Pending(payerActionUrl)
        "PAID" -> OrderState.Paid(paidAt!!)
        "FAILED" -> OrderState.Failed(failedAt!!, FailureReason.valueOf(failureReason!!))
        "CANCELLED" -> OrderState.Cancelled(paidAt!!, cancelledAt!!, cancellationReason!!)
        else -> error("unknown order status: $status")
    }

    private fun OrderItemEntity.toOrderItem() = OrderItem(
        seat = SeatRef(id.sectorId, id.row, id.number),
        holder = Holder(holderFirstName, holderLastName),
        price = Cents(price),
    )
}