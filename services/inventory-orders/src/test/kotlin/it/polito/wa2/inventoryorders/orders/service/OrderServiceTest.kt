package it.polito.wa2.inventoryorders.orders.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import it.polito.wa2.inventoryorders.ANNA
import it.polito.wa2.inventoryorders.SESSION
import it.polito.wa2.inventoryorders.common.domain.Cents
import it.polito.wa2.inventoryorders.common.domain.CurrencyCode
import it.polito.wa2.inventoryorders.common.service.CustomerLock
import it.polito.wa2.inventoryorders.common.service.Outbox
import it.polito.wa2.inventoryorders.config.OrdersProperties
import it.polito.wa2.inventoryorders.errors.OrderNotCancellable
import it.polito.wa2.inventoryorders.orders.domain.CancellationReason
import it.polito.wa2.inventoryorders.orders.domain.Email
import it.polito.wa2.inventoryorders.orders.domain.Holder
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderId
import it.polito.wa2.inventoryorders.orders.domain.OrderItem
import it.polito.wa2.inventoryorders.orders.domain.OrderState
import it.polito.wa2.inventoryorders.orders.domain.SagaState
import it.polito.wa2.inventoryorders.seat
import it.polito.wa2.inventoryorders.seats.service.SeatService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.TransactionCallback
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/** Queries are stubbed and the result is asserted; only the commands that are the point of a test are verified. */
@Tag("unit")
class OrderServiceTest {
    private val orders = mockk<OrderRepository>(relaxUnitFun = true)
    private val seats = mockk<SeatService>()
    private val customerLock = mockk<CustomerLock>(relaxUnitFun = true)
    private val outbox = mockk<Outbox>(relaxUnitFun = true)
    private val payments = mockk<PaymentsGateway>()
    private val tx = mockk<TransactionTemplate>()

    private val now = Instant.parse("2026-12-06T10:00:00Z")
    private val props = OrdersProperties(idempotencyKeyTtl = Duration.ofHours(24), refundWindow = Duration.ofHours(48))
    private val service = OrderService(orders, seats, customerLock, outbox, payments, tx, Clock.fixed(now, ZoneOffset.UTC), props)

    init {
        every { tx.execute<Any?>(any()) } answers {
            val callback = firstArg<TransactionCallback<Any?>>()
            callback.doInTransaction(mockk<TransactionStatus>(relaxed = true))
        }
    }

    private val reason = CancellationReason("Cannot attend")

    /** An order of Anna for seats F1 and F2 of session 1. */
    private fun order(
        state: OrderState,
        id: Long = 1,
        orderedAt: Instant = now.minusSeconds(3600),
        sagaState: SagaState =
            when (state) {
                is OrderState.Pending -> SagaState.PENDING_PAYMENT
                is OrderState.Paid, is OrderState.Cancelled -> SagaState.COMPLETED
                is OrderState.Failed -> SagaState.FAILED
            },
        sagaDeadline: Instant? =
            if (sagaState == SagaState.COMPLETED || sagaState == SagaState.FAILED) null else orderedAt.plus(props.paymentWindow),
        sagaAttempts: Int = 0,
    ) = Order(
        id = OrderId(id),
        session = SESSION,
        customer = ANNA,
        customerEmail = Email("anna@example.com"),
        currency = CurrencyCode("EUR"),
        orderedAt = orderedAt,
        items =
            listOf(
                OrderItem(seat(1).seat, Holder("Anna", "Rossi"), Cents(4500)),
                OrderItem(seat(2).seat, Holder("Ben", "Bianchi"), Cents(4500)),
            ),
        state = state,
        sagaState = sagaState,
        sagaDeadline = sagaDeadline,
        sagaAttempts = sagaAttempts,
    )

    private val paid = order(OrderState.Paid(now.minusSeconds(3000)))

    // ---- cancelOrder ----

    @Test
    fun `an order not paid cannot be cancelled - 409`() {
        every { orders.findById(paid.id) } returns order(OrderState.Pending(null))

        assertThatThrownBy { service.cancelOrder(ANNA, paid.id, reason) }.isInstanceOf(OrderNotCancellable::class.java)
    }

    @Test
    fun `an order already cancelled is given again, and no seat is freed - 200`() {
        every { orders.findById(paid.id) } returns order(OrderState.Cancelled(now.minusSeconds(60), reason))

        assertThat(service.cancelOrder(ANNA, paid.id, reason)).isInstanceOf(CancelOrderResult.AlreadyCancelled::class.java)
        verify(exactly = 0) { seats.releaseSold(any(), any()) }
    }

    /** The window closes refundWindow before the start: the closing instant is already too late (ADR-0005). */
    @Test
    fun `at the closing of the refund window the order is not cancelled - 409`() {
        paidOrderOfASessionStartingAt(now.plus(props.refundWindow))

        assertThatThrownBy { service.cancelOrder(ANNA, paid.id, reason) }.isInstanceOf(OrderNotCancellable::class.java)
        verify(exactly = 0) { orders.markCancelled(any(), any(), any()) }
    }

    @Test
    fun `a second before the closing the order is cancelled and its seats freed - 201`() {
        paidOrderOfASessionStartingAt(now.plus(props.refundWindow).plusSeconds(1))
        every { seats.releaseSold(any(), now) } returns true

        assertThat(service.cancelOrder(ANNA, paid.id, reason)).isInstanceOf(CancelOrderResult.Cancelled::class.java)
        verify { orders.markCancelled(paid.id, now, reason) }
        verify { seats.releaseSold(listOf(seat(1), seat(2)), now) }
        verify {
            outbox.write(
                match {
                    it.type == "order.cancelled" &&
                        it.key == paid.id.toString() &&
                        it.payload["orderId"] == paid.id.toString() &&
                        it.payload["reason"] == reason.value
                },
            )
        }
    }

    /** The seats of a paid order are SOLD: anything else is a bug, and the cancellation must not commit. */
    @Test
    fun `a seat of a paid order that is not sold stops the cancellation`() {
        paidOrderOfASessionStartingAt(now.plus(Duration.ofDays(30)))
        every { seats.releaseSold(any(), now) } returns false

        assertThatThrownBy { service.cancelOrder(ANNA, paid.id, reason) }.isInstanceOf(IllegalStateException::class.java)
    }

    // ---- listOrders ----

    @Test
    fun `a page reads one order more, to know if a next page exists`() {
        val rows = (1L..3L).map { order(paid.state, id = it, orderedAt = now.minusSeconds(it)) } // newest first
        every { orders.page(ANNA, null, MaxRows(3)) } returns rows

        val page = service.listOrders(ANNA, null, PageLimit(2))
        assertThat(page.orders).hasSize(2)
        assertThat(page.next).isEqualTo(OrderCursor(rows[1].orderedAt, rows[1].id))

        every { orders.page(ANNA, null, MaxRows(3)) } returns rows.take(2)
        assertThat(service.listOrders(ANNA, null, PageLimit(2)).next).isNull()
    }

    private fun paidOrderOfASessionStartingAt(startsAt: Instant) {
        every { orders.findById(paid.id) } returns paid
        every { orders.sessionStartsAt(SESSION) } returns startsAt
    }
}
