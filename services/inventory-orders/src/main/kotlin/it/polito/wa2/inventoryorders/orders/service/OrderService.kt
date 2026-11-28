package it.polito.wa2.inventoryorders.orders.service

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.config.OrdersProperties
import it.polito.wa2.inventoryorders.errors.IdempotencyKeyInUse
import it.polito.wa2.inventoryorders.errors.IdempotencyKeyReused
import it.polito.wa2.inventoryorders.errors.SeatNotHeld
import it.polito.wa2.inventoryorders.errors.SeatAlreadyOrdered
import it.polito.wa2.inventoryorders.orders.domain.NewOrder
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderCursor
import it.polito.wa2.inventoryorders.orders.domain.OrderDraft
import it.polito.wa2.inventoryorders.orders.domain.OrderItem
import it.polito.wa2.inventoryorders.orders.domain.PageLimit
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.HexFormat
import java.util.UUID

/** A page of orders, and the cursor of the next page (null on the last one). */
data class OrderPage(val orders: List<Order>, val next: OrderCursor?)

/** The use cases of the orders: create, list (ADR-0005). */
@Service
class OrderService(
    private val orders: OrderRepository,
    private val heldSeats: HeldSeatRepository,
    private val clock: Clock,
    private val props: OrdersProperties,
) {

    /** A new PENDING order with seats held by the customer, or the order already created with this key. */
    @Transactional
    fun createOrder(customer: CustomerId, key: UUID, input: NewOrder): Order {
        val requestHash = requestHash(input)

        // 1. Key already used: same request → the saved order; different request → 422 (ADR-0005)
        val saved = orders.findByIdempotencyKey(customer, key)
        if (saved != null) {
            if (saved.requestHash != requestHash) throw IdempotencyKeyReused()
            // TODO(saga): if the order is still PENDING without a payment, call createPayment again (ADR-0004)
            return saved.order
        }
        
        // 2. Every seat must be held by the customer and in no other open order; seats are locked in one fixed order
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)     // PostgreSQL keeps microseconds
        val seats = input.items
            .sortedWith(compareBy({ it.seat.sectorId }, { it.seat.row }, { it.seat.number }))
            .map { item ->
                val held = heldSeats.lockHeldSeat(input.session, item.seat, customer, now)
                    ?: throw SeatNotHeld(item.seat)
                // After the lock: an order that a parallel request has just committed is visible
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

        // 3. Save order and key; a parallel request with the same key but other seats loses here
        val order = try {
            orders.create(draft, key, requestHash, props.idempotencyKeyTtl)
        } catch (ex: DataIntegrityViolationException) {
            throw IdempotencyKeyInUse()
        }

        // TODO(saga): call createPayment outside this transaction and store the PayPal link (ADR-0004, ADR-0005)
        return order
    }

    /** The orders of the customer, newest first, one page at a time, by keyset on (orderedAt, id). */
    @Transactional(readOnly = true)
    fun listOrders(customer: CustomerId, after: OrderCursor?, limit: PageLimit): OrderPage {
        val rows = orders.page(customer, after, MaxRows(limit.value + 1))     // one more: is there a next page?
        val page = rows.take(limit.value)
        val next = if (rows.size > limit.value) OrderCursor(page.last().orderedAt, page.last().id) else null
        return OrderPage(page, next)
    }

    /**
     * Fingerprint of the body, to recognise a key reused for a different purchase (ADR-0005).
     * Every field is written after its length, so two different requests never give the same text.
     */
    private fun requestHash(input: NewOrder): String {
        val fields = buildList {
            add(input.session.eventId.toString())
            add(input.session.sessionId.toString())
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
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))
    }
}