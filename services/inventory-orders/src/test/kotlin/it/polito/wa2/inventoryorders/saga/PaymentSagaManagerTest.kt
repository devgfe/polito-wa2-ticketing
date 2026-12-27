package it.polito.wa2.inventoryorders.saga

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import it.polito.wa2.inventoryorders.ANNA
import it.polito.wa2.inventoryorders.SESSION
import it.polito.wa2.inventoryorders.common.domain.Cents
import it.polito.wa2.inventoryorders.common.domain.CurrencyCode
import it.polito.wa2.inventoryorders.common.service.Envelope
import it.polito.wa2.inventoryorders.common.service.Inbox
import it.polito.wa2.inventoryorders.common.service.Outbox
import it.polito.wa2.inventoryorders.common.service.OutgoingMessage
import it.polito.wa2.inventoryorders.orders.domain.Email
import it.polito.wa2.inventoryorders.orders.domain.FailureReason
import it.polito.wa2.inventoryorders.orders.domain.Holder
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderId
import it.polito.wa2.inventoryorders.orders.domain.OrderItem
import it.polito.wa2.inventoryorders.orders.domain.OrderState
import it.polito.wa2.inventoryorders.orders.domain.SagaState
import it.polito.wa2.inventoryorders.orders.service.OrderRepository
import it.polito.wa2.inventoryorders.orders.service.SagaOrder
import it.polito.wa2.inventoryorders.seat
import it.polito.wa2.inventoryorders.seats.service.SeatService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@Tag("unit")
class PaymentSagaManagerTest {
    private val orders = mockk<OrderRepository>(relaxUnitFun = true)
    private val seats = mockk<SeatService>()
    private val outbox = mockk<Outbox>(relaxUnitFun = true)
    private val inbox = mockk<Inbox>()
    private val mapper = JsonMapper.builder().build()

    private val now = Instant.parse("2026-12-18T10:05:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val saga = PaymentSagaManager(orders, seats, outbox, inbox, clock)
    private val correlationId = UUID.randomUUID()

    private fun pendingOrder(
        sagaState: SagaState = SagaState.PENDING_PAYMENT,
        deadline: Instant? = now.plus(Duration.ofMinutes(10)),
        attempts: Int = 0,
    ) = Order(
        id = OrderId(70412),
        session = SESSION,
        customer = ANNA,
        customerEmail = Email("anna@example.com"),
        currency = CurrencyCode("EUR"),
        orderedAt = now.minus(Duration.ofMinutes(5)),
        items = listOf(OrderItem(seat(1).seat, Holder("Anna", "Rossi"), Cents(4500))),
        state =
            if (sagaState == SagaState.COMPENSATING || sagaState == SagaState.FAILED) {
                OrderState.Failed(now, FailureReason.PAYMENT_EXPIRED)
            } else {
                OrderState.Pending(null)
            },
        sagaState = sagaState,
        sagaDeadline = deadline,
        sagaAttempts = attempts,
    )

    private fun envelope(
        type: String,
        payloadJson: String,
        key: String = "70412",
    ) = Envelope(
        messageId = UUID.randomUUID(),
        type = type,
        version = 1,
        occurredAt = now,
        correlationId = correlationId,
        causationId = UUID.randomUUID(),
        key = key,
        payload = mapper.readTree(payloadJson),
    )

    @Test
    fun `payment authorized while window is open confirms order and sends payment capture`() {
        val order = pendingOrder()
        every { inbox.firstSight(any(), "payment.authorized") } returns true
        every { orders.findByIdForUpdate(order.id) } returns SagaOrder(order, correlationId)

        val message = slot<OutgoingMessage>()
        every { outbox.write(capture(message)) } returns Unit

        saga.handleEvent(
            envelope(
                "payment.authorized",
                """{"orderId":"70412","paymentId":"12841","amount":{"amount":"45.00","currency":"EUR"},"authorizedAt":"$now"}""",
            ),
        )

        verify { orders.markConfirmed(order.id, now.plus(Duration.ofMinutes(1)), 1) }
        assertThat(message.captured.type).isEqualTo("payment.capture")
        assertThat(message.captured.payload["orderId"]).isEqualTo("70412")
        assertThat(message.captured.payload["amount"]).isEqualTo(mapOf("amount" to "45.00", "currency" to "EUR"))
    }

    @Test
    fun `payment authorized after deadline frees seats compensates and sends payment void`() {
        val order = pendingOrder(deadline = now.minusSeconds(1))
        every { inbox.firstSight(any(), "payment.authorized") } returns true
        every { orders.findByIdForUpdate(order.id) } returns SagaOrder(order, correlationId)
        every { seats.releaseOrdered(listOf(seat(1)), now) } returns true

        val message = slot<OutgoingMessage>()
        every { outbox.write(capture(message)) } returns Unit

        saga.handleEvent(
            envelope(
                "payment.authorized",
                """{"orderId":"70412","paymentId":"12841","amount":{"amount":"45.00","currency":"EUR"},"authorizedAt":"$now"}""",
            ),
        )

        verify { seats.releaseOrdered(listOf(seat(1)), now) }
        verify { orders.markCompensating(order.id, now, FailureReason.PAYMENT_EXPIRED, now.plus(Duration.ofMinutes(1)), 1) }
        assertThat(message.captured.type).isEqualTo("payment.void")
        assertThat(message.captured.payload).isEqualTo(mapOf("orderId" to "70412"))
    }

    @Test
    fun `payment captured on confirmed order marks sold paid completed and emits order paid`() {
        val order = pendingOrder(sagaState = SagaState.CONFIRMED)
        every { inbox.firstSight(any(), "payment.captured") } returns true
        every { orders.findByIdForUpdate(order.id) } returns SagaOrder(order, correlationId)
        every { seats.markSold(listOf(seat(1))) } returns true

        val message = slot<OutgoingMessage>()
        every { outbox.write(capture(message)) } returns Unit

        saga.handleEvent(
            envelope(
                "payment.captured",
                """{"orderId":"70412","paymentId":"12841","amount":{"amount":"45.00","currency":"EUR"},"capturedAt":"$now"}""",
            ),
        )

        verify { seats.markSold(listOf(seat(1))) }
        verify { orders.markPaid(order.id, now) }
        assertThat(message.captured.type).isEqualTo("order.paid")
        assertThat(message.captured.payload["orderId"]).isEqualTo("70412")
        assertThat(message.captured.payload["customerEmail"]).isEqualTo("anna@example.com")
        assertThat(message.captured.payload["paidAt"]).isEqualTo(now.toString())
    }

    @Test
    fun `payment captured before confirmed fails so it is retried later`() {
        val order = pendingOrder(sagaState = SagaState.PENDING_PAYMENT)
        every { inbox.firstSight(any(), "payment.captured") } returns true
        every { orders.findByIdForUpdate(order.id) } returns SagaOrder(order, correlationId)

        assertThatThrownBy {
            saga.handleEvent(
                envelope(
                    "payment.captured",
                    """{"orderId":"70412","paymentId":"12841","amount":{"amount":"45.00","currency":"EUR"},"capturedAt":"$now"}""",
                ),
            )
        }.isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `payment voided on compensating order marks failed without emitting order cancelled`() {
        val order = pendingOrder(sagaState = SagaState.COMPENSATING, attempts = 1)
        every { inbox.firstSight(any(), "payment.voided") } returns true
        every { orders.findByIdForUpdate(order.id) } returns SagaOrder(order, correlationId)

        saga.handleEvent(envelope("payment.voided", """{"orderId":"70412","paymentId":"12841"}"""))

        verify { orders.markFailed(order.id, now, FailureReason.PAYMENT_EXPIRED) }
        verify(exactly = 0) { outbox.write(any()) }
    }

    @Test
    fun `duplicate event already in inbox is ignored`() {
        every { inbox.firstSight(any(), "payment.captured") } returns false

        saga.handleEvent(
            envelope(
                "payment.captured",
                """{"orderId":"70412","paymentId":"12841","amount":{"amount":"45.00","currency":"EUR"},"capturedAt":"$now"}""",
            ),
        )

        verify(exactly = 0) { orders.findByIdForUpdate(any()) }
        verify(exactly = 0) { outbox.write(any()) }
    }

    @Test
    fun `deadline retries capture on confirmed order and alerts after five attempts`() {
        val order = pendingOrder(sagaState = SagaState.CONFIRMED, deadline = now.minusSeconds(1), attempts = 4)
        every { orders.findByIdForUpdate(order.id) } returns SagaOrder(order, correlationId)

        val message = slot<OutgoingMessage>()
        every { outbox.write(capture(message)) } returns Unit

        saga.handleDeadline(order.id, UUID.randomUUID())

        verify { orders.markConfirmed(order.id, now.plus(Duration.ofMinutes(10)), 5) }
        assertThat(message.captured.type).isEqualTo("payment.capture")
    }
}
