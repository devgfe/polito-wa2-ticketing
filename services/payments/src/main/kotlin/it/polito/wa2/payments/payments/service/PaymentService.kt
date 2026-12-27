package it.polito.wa2.payments.payments.service

import it.polito.wa2.payments.common.service.Outbox
import it.polito.wa2.payments.common.service.OutgoingMessage
import it.polito.wa2.payments.errors.AmountMismatch
import it.polito.wa2.payments.errors.NotFound
import it.polito.wa2.payments.errors.PayPalUnavailable
import it.polito.wa2.payments.observability.currentCorrelationId
import it.polito.wa2.payments.observability.withCorrelation
import it.polito.wa2.payments.payments.domain.FailureReason
import it.polito.wa2.payments.payments.domain.Payment
import it.polito.wa2.payments.payments.domain.PaymentStatus
import it.polito.wa2.payments.payments.domain.RefundStatus
import it.polito.wa2.payments.payments.domain.WebhookEvent
import it.polito.wa2.payments.payments.domain.formatMoney
import it.polito.wa2.payments.paypal.PayPalAuthorizationResult
import it.polito.wa2.payments.paypal.PayPalCaptureResult
import it.polito.wa2.payments.paypal.PayPalGateway
import it.polito.wa2.payments.paypal.PayPalRefundResult
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

sealed interface CreatePaymentResult {
    val payment: Payment

    data class Created(
        override val payment: Payment,
    ) : CreatePaymentResult

    data class Existing(
        override val payment: Payment,
    ) : CreatePaymentResult
}

private val AUTHORIZED_RECONCILE_DELAY: Duration = Duration.ofMinutes(10)

/**
 * Orchestrates local payment state, PayPal calls (outside DB transactions), outbox events,
 * webhook processing, and reconciliation according to ADR-0005, ADR-0008, ADR-0009, and ADR-0010.
 */
@Service
class PaymentService(
    private val store: PaymentStore,
    private val paypal: PayPalGateway,
    private val outbox: Outbox,
    private val tx: TransactionTemplate,
    private val clock: Clock,
    private val mapper: JsonMapper,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun createPayment(
        orderId: Long,
        amountCents: Long,
        currency: String,
        expiresAt: Instant,
    ): CreatePaymentResult {
        val correlationId = currentCorrelationId()
        val (payment, isNew, needsPayPalOrder) =
            tx.execute {
                val existing = store.findActivePaymentForUpdate(orderId)
                if (existing != null) {
                    if (existing.amountCents != amountCents || existing.currency != currency) {
                        throw AmountMismatch(
                            "Order $orderId already has a payment of ${formatMoney(existing.amountCents, existing.currency)}.",
                        )
                    }
                    Triple(existing, false, existing.status == PaymentStatus.INITIATED)
                } else {
                    val created =
                        store.createPayment(
                            orderId = orderId,
                            amountCents = amountCents,
                            currency = currency,
                            expiresAt = expiresAt,
                            correlationId = correlationId,
                            createdAt = clock.instant(),
                        )
                    Triple(created, true, true)
                }
            } ?: error("createPayment transaction returned null")

        if (!needsPayPalOrder) return CreatePaymentResult.Existing(payment)

        val ppOrder = paypal.createOrder(payment.id, orderId, amountCents, currency)
        val saved =
            tx.execute {
                store.updatePayment(
                    paymentId = payment.id,
                    status = PaymentStatus.CREATED,
                    paypalOrderId = ppOrder.paypalOrderId,
                    paymentUrl = ppOrder.approvalUrl,
                )
            } ?: error("updatePayment transaction returned null")
        return if (isNew) CreatePaymentResult.Created(saved) else CreatePaymentResult.Existing(saved)
    }

    fun listOperations(orderId: Long): List<OperationRecord> = store.listByOrderId(orderId)

    fun getOperation(id: Long): OperationRecord = store.findOperationById(id) ?: throw NotFound("psp operation $id")

    /** Handles `payment.capture` command from Inventory & orders (ADR-0010). */
    fun handleCaptureCommand(
        orderId: Long,
        causationId: UUID,
    ) {
        val snapshot = tx.execute { store.findActivePaymentForUpdate(orderId) } ?: return
        withCorrelation(snapshot.correlationId, causationId) {
            when (snapshot.status) {
                PaymentStatus.CAPTURED -> {
                    tx.execute { writePaymentCaptured(snapshot, clock.instant()) }
                }

                PaymentStatus.AUTHORIZED -> {
                    val authId = snapshot.paypalAuthorizationId ?: error("AUTHORIZED payment ${snapshot.id} missing authorization id")
                    when (val result = paypal.captureAuthorization(snapshot.id, authId, snapshot.amountCents, snapshot.currency)) {
                        is PayPalCaptureResult.Completed -> {
                            tx.execute {
                                val locked = store.findActivePaymentForUpdate(orderId) ?: return@execute
                                if (locked.status == PaymentStatus.AUTHORIZED || locked.status == PaymentStatus.PROCESSING) {
                                    val updated =
                                        store.updatePayment(
                                            paymentId = locked.id,
                                            status = PaymentStatus.CAPTURED,
                                            paypalCaptureId = result.captureId,
                                        )
                                    writePaymentCaptured(updated, clock.instant())
                                }
                            }
                        }

                        is PayPalCaptureResult.Pending -> {
                            tx.execute {
                                val locked = store.findActivePaymentForUpdate(orderId) ?: return@execute
                                if (locked.status == PaymentStatus.AUTHORIZED) {
                                    store.updatePayment(
                                        paymentId = locked.id,
                                        status = PaymentStatus.PROCESSING,
                                        paypalCaptureId = result.captureId,
                                    )
                                }
                            }
                        }

                        PayPalCaptureResult.Denied -> {
                            tx.execute {
                                val locked = store.findActivePaymentForUpdate(orderId) ?: return@execute
                                if (locked.status == PaymentStatus.AUTHORIZED || locked.status == PaymentStatus.PROCESSING) {
                                    val failed =
                                        store.updatePayment(
                                            paymentId = locked.id,
                                            status = PaymentStatus.FAILED,
                                            failureReason = FailureReason.PAYMENT_DECLINED.name,
                                        )
                                    writePaymentFailed(failed, FailureReason.PAYMENT_DECLINED, clock.instant())
                                }
                            }
                        }
                    }
                }

                else -> {
                    log.warn("ignoring payment.capture for order {} in status {}", orderId, snapshot.status)
                }
            }
        }
    }

    /** Handles `payment.void` command from Inventory & orders (ADR-0010). */
    fun handleVoidCommand(
        orderId: Long,
        causationId: UUID,
    ) {
        val snapshot = tx.execute { store.findLatestPaymentForUpdate(orderId) }
        if (snapshot == null) {
            tx.execute { writePaymentVoided(orderId, paymentId = null, occurredAt = clock.instant()) }
            return
        }
        withCorrelation(snapshot.correlationId, causationId) {
            when (snapshot.status) {
                PaymentStatus.INITIATED, PaymentStatus.CREATED -> {
                    tx.execute {
                        val locked = store.findLatestPaymentForUpdate(orderId) ?: return@execute
                        if (locked.status == PaymentStatus.INITIATED || locked.status == PaymentStatus.CREATED) {
                            store.updatePayment(paymentId = locked.id, status = PaymentStatus.VOIDED)
                            writePaymentVoided(orderId, locked.id, clock.instant())
                        }
                    }
                }

                PaymentStatus.AUTHORIZED -> {
                    snapshot.paypalAuthorizationId?.let { paypal.voidAuthorization(snapshot.id, it) }
                    tx.execute {
                        val locked = store.findLatestPaymentForUpdate(orderId) ?: return@execute
                        if (locked.status == PaymentStatus.AUTHORIZED) {
                            store.updatePayment(paymentId = locked.id, status = PaymentStatus.VOIDED)
                        }
                        writePaymentVoided(orderId, locked.id, clock.instant())
                    }
                }

                PaymentStatus.VOIDED, PaymentStatus.FAILED -> {
                    tx.execute { writePaymentVoided(orderId, snapshot.id, clock.instant()) }
                }

                PaymentStatus.PROCESSING, PaymentStatus.CAPTURED -> {
                    log.error("payment.void cannot apply to order {} in status {}", orderId, snapshot.status)
                }
            }
        }
    }

    /** Handles `order.cancelled` event by issuing an idempotent PayPal refund (ADR-0005, ADR-0010). */
    fun handleOrderCancelled(
        orderId: Long,
        causationId: UUID,
    ) {
        val payment = tx.execute { store.findActivePaymentForUpdate(orderId) } ?: return
        if (payment.status != PaymentStatus.CAPTURED) return
        val captureId = payment.paypalCaptureId ?: return

        val refund =
            tx.execute {
                val existing = store.findActiveRefundForUpdate(orderId)
                if (existing != null && existing.status != RefundStatus.INITIATED) {
                    null
                } else {
                    existing
                        ?: store.createRefund(
                            orderId = orderId,
                            amountCents = payment.amountCents,
                            currency = payment.currency,
                            correlationId = payment.correlationId,
                            createdAt = clock.instant(),
                        )
                }
            } ?: return

        withCorrelation(payment.correlationId, causationId) {
            when (val result = paypal.refundCapture(refund.id, captureId, payment.amountCents, payment.currency)) {
                is PayPalRefundResult.Completed -> {
                    tx.execute {
                        store.updateRefund(refund.id, RefundStatus.COMPLETED, paypalRefundId = result.refundId)
                    }
                }

                is PayPalRefundResult.Pending -> {
                    tx.execute {
                        store.updateRefund(refund.id, RefundStatus.PENDING, paypalRefundId = result.refundId)
                    }
                }

                PayPalRefundResult.Failed -> {
                    tx.execute {
                        store.updateRefund(refund.id, RefundStatus.FAILED, failureReason = FailureReason.PAYMENT_DECLINED.name)
                    }
                }
            }
        }
    }

    fun recordWebhook(
        eventId: String,
        eventType: String,
        resourceJson: String,
    ): Boolean =
        tx.execute {
            store.recordWebhook(eventId, eventType, resourceJson, clock.instant())
        } == true

    fun processPendingWebhooks(batchSize: Int): Int {
        val events = tx.execute { store.claimUnprocessedWebhooks(batchSize) }.orEmpty()
        events.forEach { event ->
            try {
                handleWebhookEvent(event)
                tx.execute { store.markWebhookProcessed(event.eventId, clock.instant()) }
            } catch (e: PayPalUnavailable) {
                log.warn("deferring webhook {} because PayPal is unavailable: {}", event.eventId, e.message)
            } catch (e: Exception) {
                log.error("failed to process webhook {} ({}): {}", event.eventId, event.eventType, e.message)
            }
        }
        return events.size
    }

    internal fun handleWebhookEvent(event: WebhookEvent) {
        val resource = mapper.readTree(event.resourceJson)
        val resourceId = resource.get("id")?.asString() ?: return
        val causeId = UUID.nameUUIDFromBytes(event.eventId.toByteArray(Charsets.UTF_8))

        when (event.eventType) {
            "CHECKOUT.ORDER.APPROVED" -> {
                val payment = store.findPaymentByPaypalOrderId(resourceId) ?: return
                authorizeIfOpen(payment, causeId)
            }

            "PAYMENT.AUTHORIZATION.VOIDED" -> {
                val payment = store.findPaymentByPaypalAuthorizationId(resourceId) ?: return
                withCorrelation(payment.correlationId, causeId) {
                    tx.execute {
                        val locked = store.findLatestPaymentForUpdate(payment.orderId) ?: return@execute
                        if (locked.status == PaymentStatus.AUTHORIZED || locked.status == PaymentStatus.CREATED) {
                            store.updatePayment(locked.id, PaymentStatus.VOIDED)
                            writePaymentVoided(locked.orderId, locked.id, clock.instant())
                        }
                    }
                }
            }

            "PAYMENT.CAPTURE.COMPLETED" -> {
                val payment = store.findPaymentByPaypalCaptureId(resourceId) ?: return
                withCorrelation(payment.correlationId, causeId) {
                    tx.execute {
                        val locked = store.findActivePaymentForUpdate(payment.orderId) ?: return@execute
                        if (locked.status == PaymentStatus.AUTHORIZED || locked.status == PaymentStatus.PROCESSING) {
                            val updated = store.updatePayment(locked.id, PaymentStatus.CAPTURED, paypalCaptureId = resourceId)
                            writePaymentCaptured(updated, clock.instant())
                        }
                    }
                }
            }

            "PAYMENT.CAPTURE.PENDING" -> {
                val payment = store.findPaymentByPaypalCaptureId(resourceId) ?: return
                tx.execute {
                    val locked = store.findActivePaymentForUpdate(payment.orderId) ?: return@execute
                    if (locked.status == PaymentStatus.AUTHORIZED) {
                        store.updatePayment(locked.id, PaymentStatus.PROCESSING, paypalCaptureId = resourceId)
                    }
                }
            }

            "PAYMENT.CAPTURE.DENIED" -> {
                val payment = store.findPaymentByPaypalCaptureId(resourceId) ?: return
                withCorrelation(payment.correlationId, causeId) {
                    tx.execute {
                        val locked = store.findActivePaymentForUpdate(payment.orderId) ?: return@execute
                        if (locked.status == PaymentStatus.AUTHORIZED || locked.status == PaymentStatus.PROCESSING) {
                            val failed =
                                store.updatePayment(
                                    locked.id,
                                    PaymentStatus.FAILED,
                                    failureReason = FailureReason.PAYMENT_DECLINED.name,
                                )
                            writePaymentFailed(failed, FailureReason.PAYMENT_DECLINED, clock.instant())
                        }
                    }
                }
            }

            "PAYMENT.CAPTURE.REFUNDED" -> {
                val refund = store.findRefundByPaypalRefundId(resourceId) ?: return
                tx.execute {
                    store.updateRefund(refund.id, RefundStatus.COMPLETED, paypalRefundId = resourceId)
                }
            }

            else -> {
                log.debug("ignoring PayPal webhook event type {}", event.eventType)
            }
        }
    }

    /** Reconciles non-final payments and pending refunds with PayPal (ADR-0010). */
    fun reconcile(runId: UUID) {
        val now = clock.instant()
        store.findNonFinalPayments().forEach { payment ->
            withCorrelation(payment.correlationId, runId) {
                try {
                    when (payment.status) {
                        PaymentStatus.CREATED -> {
                            val ppOrderId = payment.paypalOrderId ?: return@withCorrelation
                            if (paypal.getOrderStatus(ppOrderId) == "APPROVED") {
                                log.warn("reconciliation found approved payment {} with lost webhook", payment.id)
                                authorizeIfOpen(payment, runId)
                            }
                        }

                        PaymentStatus.AUTHORIZED -> {
                            if (Duration.between(payment.createdAt, now) >= AUTHORIZED_RECONCILE_DELAY) {
                                log.warn("reconciliation republishing payment.authorized for payment {}", payment.id)
                                tx.execute { writePaymentAuthorized(payment, now) }
                            }
                        }

                        PaymentStatus.PROCESSING -> {
                            val captureId = payment.paypalCaptureId ?: return@withCorrelation
                            when (paypal.getCaptureStatus(captureId)) {
                                "COMPLETED" -> {
                                    log.warn("reconciliation found completed capture for payment {}", payment.id)
                                    tx.execute {
                                        val updated = store.updatePayment(payment.id, PaymentStatus.CAPTURED)
                                        writePaymentCaptured(updated, now)
                                    }
                                }

                                "DECLINED" -> {
                                    log.warn("reconciliation found denied capture for payment {}", payment.id)
                                    tx.execute {
                                        val failed =
                                            store.updatePayment(
                                                payment.id,
                                                PaymentStatus.FAILED,
                                                failureReason = FailureReason.PAYMENT_DECLINED.name,
                                            )
                                        writePaymentFailed(failed, FailureReason.PAYMENT_DECLINED, now)
                                    }
                                }
                            }
                        }

                        else -> Unit
                    }
                } catch (e: Exception) {
                    log.warn("reconciliation failed for payment {}: {}", payment.id, e.message)
                }
            }
        }

        store.findPendingRefunds().forEach { refund ->
            withCorrelation(refund.correlationId, runId) {
                try {
                    val ppRefundId = refund.paypalRefundId ?: return@withCorrelation
                    if (paypal.getRefundStatus(ppRefundId) == "COMPLETED") {
                        log.warn("reconciliation found completed refund {}", refund.id)
                        tx.execute { store.updateRefund(refund.id, RefundStatus.COMPLETED) }
                    }
                } catch (e: Exception) {
                    log.warn("reconciliation failed for refund {}: {}", refund.id, e.message)
                }
            }
        }
    }

    private fun authorizeIfOpen(
        payment: Payment,
        causeId: UUID,
    ) {
        val now = clock.instant()
        withCorrelation(payment.correlationId, causeId) {
            if (!now.isBefore(payment.expiresAt)) {
                tx.execute {
                    val locked = store.findActivePaymentForUpdate(payment.orderId) ?: return@execute
                    if (locked.status == PaymentStatus.CREATED) {
                        val failed =
                            store.updatePayment(
                                locked.id,
                                PaymentStatus.FAILED,
                                failureReason = FailureReason.PAYMENT_EXPIRED.name,
                            )
                        writePaymentFailed(failed, FailureReason.PAYMENT_EXPIRED, now)
                    }
                }
                return@withCorrelation
            }

            val ppOrderId = payment.paypalOrderId ?: return@withCorrelation
            if (payment.status != PaymentStatus.CREATED) return@withCorrelation
            when (val result = paypal.authorizeOrder(payment.id, ppOrderId)) {
                is PayPalAuthorizationResult.Authorized -> {
                    tx.execute {
                        val locked = store.findActivePaymentForUpdate(payment.orderId) ?: return@execute
                        if (locked.status == PaymentStatus.CREATED) {
                            val updated =
                                store.updatePayment(
                                    locked.id,
                                    PaymentStatus.AUTHORIZED,
                                    paypalAuthorizationId = result.authorizationId,
                                )
                            writePaymentAuthorized(updated, clock.instant())
                        }
                    }
                }

                PayPalAuthorizationResult.Declined -> {
                    tx.execute {
                        val locked = store.findActivePaymentForUpdate(payment.orderId) ?: return@execute
                        if (locked.status == PaymentStatus.CREATED) {
                            val failed =
                                store.updatePayment(
                                    locked.id,
                                    PaymentStatus.FAILED,
                                    failureReason = FailureReason.PAYMENT_DECLINED.name,
                                )
                            writePaymentFailed(failed, FailureReason.PAYMENT_DECLINED, clock.instant())
                        }
                    }
                }
            }
        }
    }

    private fun writePaymentAuthorized(
        payment: Payment,
        occurredAt: Instant,
    ) {
        outbox.write(
            OutgoingMessage(
                type = "payment.authorized",
                key = payment.orderId.toString(),
                occurredAt = occurredAt,
                payload =
                    mapOf(
                        "orderId" to payment.orderId.toString(),
                        "paymentId" to payment.id.toString(),
                        "amount" to formatMoney(payment.amountCents, payment.currency),
                        "authorizedAt" to occurredAt.toString(),
                    ),
            ),
        )
    }

    private fun writePaymentCaptured(
        payment: Payment,
        occurredAt: Instant,
    ) {
        outbox.write(
            OutgoingMessage(
                type = "payment.captured",
                key = payment.orderId.toString(),
                occurredAt = occurredAt,
                payload =
                    mapOf(
                        "orderId" to payment.orderId.toString(),
                        "paymentId" to payment.id.toString(),
                        "amount" to formatMoney(payment.amountCents, payment.currency),
                        "capturedAt" to occurredAt.toString(),
                    ),
            ),
        )
    }

    private fun writePaymentVoided(
        orderId: Long,
        paymentId: Long?,
        occurredAt: Instant,
    ) {
        val payload =
            buildMap<String, Any?> {
                put("orderId", orderId.toString())
                if (paymentId != null) put("paymentId", paymentId.toString())
            }
        outbox.write(
            OutgoingMessage(
                type = "payment.voided",
                key = orderId.toString(),
                occurredAt = occurredAt,
                payload = payload,
            ),
        )
    }

    private fun writePaymentFailed(
        payment: Payment,
        reason: FailureReason,
        occurredAt: Instant,
    ) {
        outbox.write(
            OutgoingMessage(
                type = "payment.failed",
                key = payment.orderId.toString(),
                occurredAt = occurredAt,
                payload =
                    mapOf(
                        "orderId" to payment.orderId.toString(),
                        "paymentId" to payment.id.toString(),
                        "reason" to reason.name,
                    ),
            ),
        )
    }
}
