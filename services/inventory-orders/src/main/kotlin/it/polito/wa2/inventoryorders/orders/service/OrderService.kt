package it.polito.wa2.inventoryorders.orders.service

import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.domain.SessionSeatId
import it.polito.wa2.inventoryorders.common.service.CustomerLock
import it.polito.wa2.inventoryorders.common.service.Outbox
import it.polito.wa2.inventoryorders.common.service.OutgoingMessage
import it.polito.wa2.inventoryorders.config.OrdersProperties
import it.polito.wa2.inventoryorders.errors.IdempotencyKeyReused
import it.polito.wa2.inventoryorders.errors.NotFound
import it.polito.wa2.inventoryorders.errors.OrderNotCancellable
import it.polito.wa2.inventoryorders.errors.SeatNotHeld
import it.polito.wa2.inventoryorders.orders.domain.CancellationReason
import it.polito.wa2.inventoryorders.orders.domain.IdempotencyKey
import it.polito.wa2.inventoryorders.orders.domain.NewOrder
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderDraft
import it.polito.wa2.inventoryorders.orders.domain.OrderId
import it.polito.wa2.inventoryorders.orders.domain.OrderItem
import it.polito.wa2.inventoryorders.orders.domain.OrderState
import it.polito.wa2.inventoryorders.orders.domain.RequestHash
import it.polito.wa2.inventoryorders.orders.domain.SagaState
import it.polito.wa2.inventoryorders.seats.service.SeatService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.net.URI
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.util.HexFormat

/** Where a page of orders starts: after this order, in the list sorted newest first. */
data class OrderCursor(
    val orderedAt: Instant,
    val id: OrderId,
)

/** How many orders a page has. */
data class PageLimit(
    val value: Int,
) {
    init {
        require(value in 1..MAX) { "a page has 1 to $MAX orders" }
    }

    override fun toString() = value.toString()

    companion object {
        const val DEFAULT = 20
        const val MAX = 200
    }
}

/** A page of orders, and the cursor of the next page (null on the last one). */
data class OrderPage(
    val orders: List<Order>,
    val next: OrderCursor?,
)

/** Result of cancelOrder: in both cases the order is now CANCELLED. */
sealed interface CancelOrderResult {
    val order: Order

    /** Cancelled now: 201. */
    data class Cancelled(
        override val order: Order,
    ) : CancelOrderResult

    /** Already cancelled by an earlier request: 200, with the order as it was saved. */
    data class AlreadyCancelled(
        override val order: Order,
    ) : CancelOrderResult
}

/**
 * The use cases of the orders: create, read, list and cancel (ADR-0005). Each one reads the clock once.
 * The seats change only through SeatService, which keeps the seat map and its stream up to date.
 */
@Service
class OrderService(
    private val orders: OrderRepository,
    private val seats: SeatService,
    private val customerLock: CustomerLock,
    private val outbox: Outbox,
    private val payments: PaymentsGateway,
    private val tx: TransactionTemplate,
    private val clock: Clock,
    private val props: OrdersProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * A new PENDING order with seats held by the customer, or the order already created with this key.
     * Split into 3 steps (ADR-0010): tx1 commits CREATED order, sync createPayment runs outside tx,
     * tx2 stores the payment link and moves to PENDING_PAYMENT if still CREATED.
     */
    fun createOrder(
        customer: CustomerId,
        key: IdempotencyKey,
        input: NewOrder,
    ): Order {
        val now = clock.instant()
        val (order, needsPayment) =
            tx.execute {
                // 1. One request of this customer at a time: a parallel retry with the same key
                //    waits here, then finds the order saved by the first one (ADR-0005)
                customerLock.lock(customer)

                // 2. Key already used: same request → the saved order; different request → 422 (ADR-0005)
                val requestHash = requestHash(input)
                val saved = orders.findByIdempotencyKey(customer, key)
                if (saved != null) {
                    if (saved.requestHash != requestHash) throw IdempotencyKeyReused()
                    val windowOpen = saved.order.sagaDeadline?.let { now.isBefore(it) } ?: false
                    val retryPayment = saved.order.sagaState == SagaState.CREATED && windowOpen
                    if (retryPayment) {
                        log.info("retrying createPayment for order {} (order_id={})", saved.order.id, saved.order.id)
                    }
                    return@execute saved.order to retryPayment
                }

                // 3. Every seat goes from HELD to ORDERED, in one UPDATE each (ADR-0003)
                val items =
                    input.items
                        .sortedBy { it.seat }
                        .map { item ->
                            val price =
                                seats.markOrdered(SessionSeatId(input.session, item.seat), customer, now)
                                    ?: throw SeatNotHeld(item.seat)
                            OrderItem(item.seat, item.holder, price)
                        }

                // 4. Save order (CREATED with sagaDeadline) and idempotency key
                val draft =
                    OrderDraft(
                        session = input.session,
                        customer = customer,
                        customerEmail = input.customerEmail,
                        orderedAt = now,
                        items = items,
                    )
                val created =
                    orders.create(
                        draft,
                        key,
                        requestHash,
                        now.plus(props.idempotencyKeyTtl),
                        sagaDeadline = now.plus(props.paymentWindow),
                    )
                created to true
            } ?: error("createOrder transaction returned null")

        if (!needsPayment) return order

        val expiresAt = order.sagaDeadline ?: order.orderedAt.plus(props.paymentWindow)
        val createdPayment = payments.createPayment(order, expiresAt)

        return tx.execute {
            orders.storePaymentLink(order.id, createdPayment.paymentUrl.toString())
            orders.findById(order.id)
                ?: order.copy(
                    state = OrderState.Pending(URI.create(createdPayment.paymentUrl.toString())),
                    sagaState = SagaState.PENDING_PAYMENT,
                )
        } ?: error("storePaymentLink transaction returned null")
    }

    /** An order of the customer; 404 also when it belongs to another customer, so that its existence is hidden. */
    @Transactional(readOnly = true)
    fun getOrder(
        customer: CustomerId,
        id: OrderId,
    ): Order = orders.findById(id)?.takeIf { it.customer == customer } ?: throw NotFound("order $id")

    /** The orders of the customer, newest first, one page at a time. */
    @Transactional(readOnly = true)
    fun listOrders(
        customer: CustomerId,
        after: OrderCursor?,
        limit: PageLimit,
    ): OrderPage {
        val rows = orders.page(customer, after, MaxRows(limit.value + 1)) // one more: is there a next page?
        val page = rows.take(limit.value)
        val next = if (rows.size > limit.value) OrderCursor(page.last().orderedAt, page.last().id) else null
        return OrderPage(page, next)
    }

    /** Cancels a paid order of the customer within the refund window, and frees its seats (ADR-0005). */
    @Transactional
    fun cancelOrder(
        customer: CustomerId,
        id: OrderId,
        reason: CancellationReason,
    ): CancelOrderResult {
        // 1. One request of this customer at a time: two cancellations of the same order run one after the other
        customerLock.lock(customer)
        val now = clock.instant()
        val order = orders.findById(id)?.takeIf { it.customer == customer } ?: throw NotFound("order $id")

        // 2. Only a paid order can be cancelled; a repeated request gets the order already cancelled
        when (order.state) {
            is OrderState.Paid -> {}
            is OrderState.Cancelled -> return CancelOrderResult.AlreadyCancelled(order)
            else -> throw OrderNotCancellable("order $id is not paid")
        }

        // 3. The refund window closes refundWindow before the session starts
        val startsAt = orders.sessionStartsAt(order.session) ?: error("session ${order.session} of order $id not found")
        val closesAt = startsAt.minus(props.refundWindow)
        if (now >= closesAt) throw OrderNotCancellable("the refund window of order $id closed at $closesAt")

        // 4. The order becomes CANCELLED and its seats FREE. The seats of a paid order are SOLD:
        //    any other state is a bug, and the exception rolls back the whole cancellation
        orders.markCancelled(id, now, reason)
        val seatIds = order.items.map { SessionSeatId(order.session, it.seat) }
        check(seats.releaseSold(seatIds, now)) { "a seat of the paid order $id is not sold" }

        outbox.write(
            OutgoingMessage(
                type = "order.cancelled",
                key = id.toString(),
                occurredAt = now,
                payload =
                    mapOf(
                        "orderId" to id.toString(),
                        "cancelledAt" to now.toString(),
                        "reason" to reason.value,
                    ),
            ),
        )
        return CancelOrderResult.Cancelled(order.copy(state = OrderState.Cancelled(now, reason)))
    }

    /** Deletes the Idempotency-Keys that have expired, at most max in one transaction (ADR-0005); returns how many. */
    @Transactional
    fun deleteExpiredKeys(max: Int): Int = orders.deleteExpiredKeys(clock.instant(), max)

    /**
     * Fingerprint of the request, to tell a retry from a key reused for another purchase (ADR-0005).
     * Each field is preceded by its length, so two different requests never give the same text.
     */
    private fun requestHash(input: NewOrder): RequestHash {
        val fields =
            buildList {
                add(
                    input.session.eventId.value
                        .toString(),
                )
                add(
                    input.session.sessionId.value
                        .toString(),
                )
                add(input.customerEmail.value)
                input.items.forEach {
                    add(
                        it.seat.sectorId.value
                            .toString(),
                    )
                    add(it.seat.row.value)
                    add(
                        it.seat.number.value
                            .toString(),
                    )
                    add(it.holder.firstName)
                    add(it.holder.lastName)
                }
            }
        val text = fields.joinToString("") { "${it.length}:$it" }
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return RequestHash(HexFormat.of().formatHex(digest))
    }
}
