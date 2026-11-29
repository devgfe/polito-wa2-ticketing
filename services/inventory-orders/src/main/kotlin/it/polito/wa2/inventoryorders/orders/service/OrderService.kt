package it.polito.wa2.inventoryorders.orders.service

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.config.OrdersProperties
import it.polito.wa2.inventoryorders.errors.IdempotencyKeyInUse
import it.polito.wa2.inventoryorders.errors.IdempotencyKeyReused
import it.polito.wa2.inventoryorders.errors.SeatAlreadyOrdered
import it.polito.wa2.inventoryorders.errors.SeatNotHeld
import it.polito.wa2.inventoryorders.orders.domain.IdempotencyKey
import it.polito.wa2.inventoryorders.orders.domain.NewOrder
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderDraft
import it.polito.wa2.inventoryorders.orders.domain.OrderId
import it.polito.wa2.inventoryorders.orders.domain.OrderItem
import it.polito.wa2.inventoryorders.orders.domain.RequestHash
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.HexFormat

/** Where a page of orders starts: after this order, in the list sorted newest first. */
data class OrderCursor(val orderedAt: Instant, val id: OrderId) {
    companion object
}

/** How many orders a page has. */
data class PageLimit(val value: Int) {
    init { require(value in 1..MAX) { "a page has 1 to $MAX orders" } }
    override fun toString() = value.toString()

    companion object {
        const val DEFAULT = 20
        const val MAX = 200
    }
}

/** A page of orders, and the cursor of the next page (null on the last one). */
data class OrderPage(val orders: List<Order>, val next: OrderCursor?)

/** The use cases of the orders: create and list (ADR-0005). */
@Service
class OrderService(
    private val orders: OrderRepository,
    private val heldSeats: HeldSeatRepository,
    private val clock: Clock,
    private val props: OrdersProperties,
) {

    /** A new PENDING order with seats held by the customer, or the order already created with this key. */
    @Transactional
    fun createOrder(customer: CustomerId, key: IdempotencyKey, input: NewOrder): Order {
        val requestHash = requestHash(input)

        // 1. Key already used: same request → the saved order; different request → 422 (ADR-0005)
        val saved = orders.findByIdempotencyKey(customer, key)
        if (saved != null) {
            if (saved.requestHash != requestHash) throw IdempotencyKeyReused()
            // TODO(saga): if the order is still PENDING without a payment, call createPayment again (ADR-0004)
            return saved.order
        }

        // 2. Every seat must be held by the customer and in no other open order
        val now = now()
        val seats = input.items
            .sortedBy { it.seat }
            .map { item ->
                val held = heldSeats.lockHeldSeat(input.session, item.seat, customer, now)
                    ?: throw SeatNotHeld(item.seat)
                // After the lock, an order just committed by a parallel request is visible
                if (orders.isInOpenOrder(input.session, item.seat)) {
                    // that request had our key: this one is its retry
                    if (orders.findByIdempotencyKey(customer, key) != null) throw IdempotencyKeyInUse()
                    throw SeatAlreadyOrdered(item.seat)
                }
                item to held
            }

        val draft = OrderDraft(
            session = input.session,
            customer = customer,
            customerEmail = input.customerEmail,
            orderedAt = now,
            items = seats.map { (item, held) -> OrderItem(item.seat, item.holder, held.price) },
        )

        // 3. Save order and key, valid for idempotencyKeyTtl from now; a parallel request with the same key but other seats fails here
        val order = try {
            orders.create(draft, key, requestHash, now.plus(props.idempotencyKeyTtl))
        } catch (ex: DataIntegrityViolationException) {
            throw IdempotencyKeyInUse()
        }

        // TODO(saga): call createPayment outside this transaction and store the PayPal link (ADR-0004, ADR-0005)
        return order
    }

    /** The orders of the customer, newest first, one page at a time. */
    @Transactional(readOnly = true)
    fun listOrders(customer: CustomerId, after: OrderCursor?, limit: PageLimit): OrderPage {
        val rows = orders.page(customer, after, MaxRows(limit.value + 1))     // one more: is there a next page?
        val page = rows.take(limit.value)
        val next = if (rows.size > limit.value) OrderCursor(page.last().orderedAt, page.last().id) else null
        return OrderPage(page, next)
    }

    /**
     * Fingerprint of the request, to tell a retry from a key reused for another purchase (ADR-0005).
     * Each field is preceded by its length, so two different requests never give the same text.
     */
    private fun requestHash(input: NewOrder): RequestHash {
        val fields = buildList {
            add(input.session.eventId.value.toString())
            add(input.session.sessionId.value.toString())
            add(input.customerEmail.value)
            input.items.forEach {
                add(it.seat.sectorId.toString())
                add(it.seat.row)
                add(it.seat.number.toString())
                add(it.holder.firstName)
                add(it.holder.lastName)
            }
        }
        val text = fields.joinToString("") { "${it.length}:$it" }
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return RequestHash(HexFormat.of().formatHex(digest))
    }
    
    /** The current time, to the microsecond: the precision that PostgreSQL keeps. */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}