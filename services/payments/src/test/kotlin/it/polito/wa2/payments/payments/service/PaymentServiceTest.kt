package it.polito.wa2.payments.payments.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import it.polito.wa2.payments.common.service.Outbox
import it.polito.wa2.payments.common.service.OutgoingMessage
import it.polito.wa2.payments.errors.AmountMismatch
import it.polito.wa2.payments.payments.domain.Payment
import it.polito.wa2.payments.payments.domain.PaymentStatus
import it.polito.wa2.payments.payments.domain.WebhookEvent
import it.polito.wa2.payments.paypal.PayPalAuthorizationResult
import it.polito.wa2.payments.paypal.PayPalCaptureResult
import it.polito.wa2.payments.paypal.PayPalGateway
import it.polito.wa2.payments.paypal.PayPalOrderCreated
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.TransactionCallback
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@Tag("unit")
class PaymentServiceTest {
    private val store = mockk<PaymentStore>(relaxUnitFun = true)
    private val paypal = mockk<PayPalGateway>(relaxUnitFun = true)
    private val outbox = mockk<Outbox>(relaxUnitFun = true)
    private val tx = mockk<TransactionTemplate>()
    private val now = Instant.parse("2026-12-18T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val mapper = JsonMapper.builder().build()
    private val service = PaymentService(store, paypal, outbox, tx, clock, mapper)
    private val correlationId = UUID.randomUUID()

    init {
        every { tx.execute<Any?>(any()) } answers {
            val callback = firstArg<TransactionCallback<Any?>>()
            callback.doInTransaction(mockk<TransactionStatus>(relaxed = true))
        }
    }

    private fun payment(
        status: PaymentStatus,
        expiresAt: Instant = now.plus(Duration.ofMinutes(15)),
        authId: String? = "AUTH-1",
    ) = Payment(
        id = 10L,
        orderId = 70412L,
        status = status,
        amountCents = 4500L,
        currency = "EUR",
        createdAt = now.minus(Duration.ofMinutes(1)),
        expiresAt = expiresAt,
        correlationId = correlationId,
        paypalOrderId = "PP-ORDER-1",
        paymentUrl = "https://www.sandbox.paypal.com/checkoutnow?token=PP-ORDER-1",
        paypalAuthorizationId = authId,
        paypalCaptureId = null,
        failureReason = null,
    )

    @Test
    fun `createPayment creates INITIATED row calls PayPal and moves to CREATED`() {
        val initiated = payment(PaymentStatus.INITIATED)
        val created = payment(PaymentStatus.CREATED)
        every { store.findActivePaymentForUpdate(70412L) } returns null
        every { store.createPayment(70412L, 4500L, "EUR", any(), any(), now) } returns initiated
        every { paypal.createOrder(10L, 70412L, 4500L, "EUR") } returns
            PayPalOrderCreated("PP-ORDER-1", "https://www.sandbox.paypal.com/checkoutnow?token=PP-ORDER-1")
        every {
            store.updatePayment(10L, PaymentStatus.CREATED, paypalOrderId = "PP-ORDER-1", paymentUrl = any())
        } returns created

        val result = service.createPayment(70412L, 4500L, "EUR", now.plus(Duration.ofMinutes(15)))

        assertThat(result).isInstanceOf(CreatePaymentResult.Created::class.java)
        assertThat(result.payment.status).isEqualTo(PaymentStatus.CREATED)
    }

    @Test
    fun `createPayment rejects mismatched amount for existing order payment`() {
        every { store.findActivePaymentForUpdate(70412L) } returns payment(PaymentStatus.CREATED)

        assertThatThrownBy {
            service.createPayment(70412L, 9000L, "EUR", now.plus(Duration.ofMinutes(15)))
        }.isInstanceOf(AmountMismatch::class.java)
    }

    @Test
    fun `approval webhook after expiry fails payment without calling PayPal authorize`() {
        val expired = payment(PaymentStatus.CREATED, expiresAt = now.minusSeconds(1))
        val failed = expired.copy(status = PaymentStatus.FAILED, failureReason = "PAYMENT_EXPIRED")
        every { store.findPaymentByPaypalOrderId("PP-ORDER-1") } returns expired
        every { store.findActivePaymentForUpdate(70412L) } returns expired
        every { store.updatePayment(10L, PaymentStatus.FAILED, failureReason = "PAYMENT_EXPIRED") } returns failed

        val msg = slot<OutgoingMessage>()
        every { outbox.write(capture(msg)) } returns Unit

        service.handleWebhookEvent(WebhookEvent("EV-1", "CHECKOUT.ORDER.APPROVED", """{"id":"PP-ORDER-1"}""", now))

        verify(exactly = 0) { paypal.authorizeOrder(any(), any()) }
        assertThat(msg.captured.type).isEqualTo("payment.failed")
        assertThat(msg.captured.payload["reason"]).isEqualTo("PAYMENT_EXPIRED")
    }

    @Test
    fun `approval webhook within window authorizes and emits payment authorized`() {
        val p = payment(PaymentStatus.CREATED)
        val authorized = p.copy(status = PaymentStatus.AUTHORIZED, paypalAuthorizationId = "AUTH-99")
        every { store.findPaymentByPaypalOrderId("PP-ORDER-1") } returns p
        every { store.findActivePaymentForUpdate(70412L) } returns p
        every { paypal.authorizeOrder(10L, "PP-ORDER-1") } returns PayPalAuthorizationResult.Authorized("AUTH-99")
        every { store.updatePayment(10L, PaymentStatus.AUTHORIZED, paypalAuthorizationId = "AUTH-99") } returns authorized

        val msg = slot<OutgoingMessage>()
        every { outbox.write(capture(msg)) } returns Unit

        service.handleWebhookEvent(WebhookEvent("EV-2", "CHECKOUT.ORDER.APPROVED", """{"id":"PP-ORDER-1"}""", now))

        assertThat(msg.captured.type).isEqualTo("payment.authorized")
        assertThat(msg.captured.payload["amount"]).isEqualTo(mapOf("amount" to "45.00", "currency" to "EUR"))
    }

    @Test
    fun `capture command captures authorization and emits payment captured`() {
        val p = payment(PaymentStatus.AUTHORIZED)
        val captured = p.copy(status = PaymentStatus.CAPTURED, paypalCaptureId = "CAP-1")
        every { store.findActivePaymentForUpdate(70412L) } returns p
        every { paypal.captureAuthorization(10L, "AUTH-1", 4500L, "EUR") } returns PayPalCaptureResult.Completed("CAP-1")
        every { store.updatePayment(10L, PaymentStatus.CAPTURED, paypalCaptureId = "CAP-1") } returns captured

        val msg = slot<OutgoingMessage>()
        every { outbox.write(capture(msg)) } returns Unit

        service.handleCaptureCommand(70412L, UUID.randomUUID())

        assertThat(msg.captured.type).isEqualTo("payment.captured")
        assertThat(msg.captured.payload["orderId"]).isEqualTo("70412")
    }

    @Test
    fun `void command with no payment still emits payment voided`() {
        every { store.findLatestPaymentForUpdate(70412L) } returns null

        val msg = slot<OutgoingMessage>()
        every { outbox.write(capture(msg)) } returns Unit

        service.handleVoidCommand(70412L, UUID.randomUUID())

        assertThat(msg.captured.type).isEqualTo("payment.voided")
        assertThat(msg.captured.payload).isEqualTo(mapOf("orderId" to "70412"))
    }
}
