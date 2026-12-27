package it.polito.wa2.payments.payments.store

import it.polito.wa2.payments.payments.domain.OperationKind
import it.polito.wa2.payments.payments.domain.Payment
import it.polito.wa2.payments.payments.domain.PaymentStatus
import it.polito.wa2.payments.payments.domain.Refund
import it.polito.wa2.payments.payments.domain.RefundStatus
import it.polito.wa2.payments.payments.domain.WebhookEvent
import it.polito.wa2.payments.payments.service.OperationRecord
import it.polito.wa2.payments.payments.service.PaymentStore
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

@Repository
class JdbcPaymentStore(
    private val operations: PspOperationJpaRepository,
    private val payments: PayPalPaymentJpaRepository,
    private val refunds: PayPalRefundJpaRepository,
    private val webhooks: WebhookInboxJpaRepository,
) : PaymentStore {
    override fun listByOrderId(orderId: Long): List<OperationRecord> =
        operations.findByOrderIdOrderByCreatedAtAscIdAsc(orderId).map(::toRecord)

    override fun findOperationById(id: Long): OperationRecord? = operations.findByIdOrNull(id)?.let(::toRecord)

    override fun findActivePaymentForUpdate(orderId: Long): Payment? = operations.findActivePaymentForUpdate(orderId)?.let(::toPayment)

    override fun findLatestPaymentForUpdate(orderId: Long): Payment? =
        operations.findPaymentsByOrderIdForUpdate(orderId).firstOrNull()?.let(::toPayment)

    override fun findPaymentByPaypalOrderId(paypalOrderId: String): Payment? =
        payments.findByPaypalOrderId(paypalOrderId)?.let { p ->
            operations.findByIdOrNull(p.operationId)?.let { toPayment(it, p) }
        }

    override fun findPaymentByPaypalAuthorizationId(authorizationId: String): Payment? =
        payments.findByPaypalAuthorizationId(authorizationId)?.let { p ->
            operations.findByIdOrNull(p.operationId)?.let { toPayment(it, p) }
        }

    override fun findPaymentByPaypalCaptureId(captureId: String): Payment? =
        payments.findByPaypalCaptureId(captureId)?.let { p ->
            operations.findByIdOrNull(p.operationId)?.let { toPayment(it, p) }
        }

    override fun findNonFinalPayments(): List<Payment> = operations.findNonFinalPayments().map(::toPayment)

    override fun createPayment(
        orderId: Long,
        amountCents: Long,
        currency: String,
        expiresAt: Instant,
        correlationId: UUID,
        createdAt: Instant,
    ): Payment {
        val op =
            operations.saveAndFlush(
                PspOperationEntity(
                    kind = OperationKind.PAYMENT.name,
                    orderId = orderId,
                    status = PaymentStatus.INITIATED.name,
                    amount = amountCents,
                    currency = currency,
                    createdAt = createdAt,
                    correlationId = correlationId,
                ),
            )
        val opId = checkNotNull(op.id)
        val pp = payments.saveAndFlush(PayPalPaymentEntity(operationId = opId, expiresAt = expiresAt))
        return toPayment(op, pp)
    }

    override fun updatePayment(
        paymentId: Long,
        status: PaymentStatus,
        paypalOrderId: String?,
        paymentUrl: String?,
        paypalAuthorizationId: String?,
        paypalCaptureId: String?,
        failureReason: String?,
    ): Payment {
        val op = operations.findByIdOrNull(paymentId) ?: error("payment $paymentId not found")
        val pp = payments.findByIdOrNull(paymentId) ?: error("paypal_payment $paymentId not found")
        op.status = status.name
        if (failureReason != null) op.failureReason = failureReason
        if (paypalOrderId != null) pp.paypalOrderId = paypalOrderId
        if (paymentUrl != null) pp.paymentUrl = paymentUrl
        if (paypalAuthorizationId != null) pp.paypalAuthorizationId = paypalAuthorizationId
        if (paypalCaptureId != null) pp.paypalCaptureId = paypalCaptureId
        return toPayment(op, pp)
    }

    override fun findActiveRefundForUpdate(orderId: Long): Refund? = operations.findActiveRefundForUpdate(orderId)?.let(::toRefund)

    override fun findRefundByPaypalRefundId(paypalRefundId: String): Refund? =
        refunds.findByPaypalRefundId(paypalRefundId)?.let { r ->
            operations.findByIdOrNull(r.operationId)?.let { toRefund(it, r) }
        }

    override fun findPendingRefunds(): List<Refund> = operations.findPendingRefunds().map(::toRefund)

    override fun createRefund(
        orderId: Long,
        amountCents: Long,
        currency: String,
        correlationId: UUID,
        createdAt: Instant,
    ): Refund {
        val op =
            operations.saveAndFlush(
                PspOperationEntity(
                    kind = OperationKind.REFUND.name,
                    orderId = orderId,
                    status = RefundStatus.INITIATED.name,
                    amount = amountCents,
                    currency = currency,
                    createdAt = createdAt,
                    correlationId = correlationId,
                ),
            )
        val opId = checkNotNull(op.id)
        val rf = refunds.saveAndFlush(PayPalRefundEntity(operationId = opId))
        return toRefund(op, rf)
    }

    override fun updateRefund(
        refundId: Long,
        status: RefundStatus,
        paypalRefundId: String?,
        failureReason: String?,
    ): Refund {
        val op = operations.findByIdOrNull(refundId) ?: error("refund $refundId not found")
        val rf = refunds.findByIdOrNull(refundId) ?: error("paypal_refund $refundId not found")
        op.status = status.name
        if (failureReason != null) op.failureReason = failureReason
        if (paypalRefundId != null) rf.paypalRefundId = paypalRefundId
        return toRefund(op, rf)
    }

    override fun recordWebhook(
        eventId: String,
        eventType: String,
        resourceJson: String,
        receivedAt: Instant,
    ): Boolean = webhooks.recordIfAbsent(eventId, eventType, resourceJson, receivedAt) == 1

    override fun claimUnprocessedWebhooks(batchSize: Int): List<WebhookEvent> =
        webhooks.claimUnprocessed(batchSize).map {
            WebhookEvent(it.eventId, it.eventType, it.resource, it.receivedAt)
        }

    override fun markWebhookProcessed(
        eventId: String,
        processedAt: Instant,
    ) {
        webhooks.findByIdOrNull(eventId)?.processedAt = processedAt
    }

    private fun toRecord(op: PspOperationEntity): OperationRecord =
        when (OperationKind.valueOf(op.kind)) {
            OperationKind.PAYMENT -> OperationRecord.PaymentOp(toPayment(op))
            OperationKind.REFUND -> OperationRecord.RefundOp(toRefund(op))
        }

    private fun toPayment(op: PspOperationEntity): Payment {
        val id = checkNotNull(op.id)
        val pp = payments.findByIdOrNull(id) ?: error("paypal_payment $id not found")
        return toPayment(op, pp)
    }

    private fun toPayment(
        op: PspOperationEntity,
        pp: PayPalPaymentEntity,
    ) = Payment(
        id = checkNotNull(op.id),
        orderId = op.orderId,
        status = PaymentStatus.valueOf(op.status),
        amountCents = op.amount,
        currency = op.currency,
        createdAt = op.createdAt,
        expiresAt = pp.expiresAt,
        correlationId = op.correlationId,
        paypalOrderId = pp.paypalOrderId,
        paymentUrl = pp.paymentUrl,
        paypalAuthorizationId = pp.paypalAuthorizationId,
        paypalCaptureId = pp.paypalCaptureId,
        failureReason = op.failureReason,
    )

    private fun toRefund(op: PspOperationEntity): Refund {
        val id = checkNotNull(op.id)
        val rf = refunds.findByIdOrNull(id) ?: error("paypal_refund $id not found")
        return toRefund(op, rf)
    }

    private fun toRefund(
        op: PspOperationEntity,
        rf: PayPalRefundEntity,
    ) = Refund(
        id = checkNotNull(op.id),
        orderId = op.orderId,
        status = RefundStatus.valueOf(op.status),
        amountCents = op.amount,
        currency = op.currency,
        createdAt = op.createdAt,
        correlationId = op.correlationId,
        paypalRefundId = rf.paypalRefundId,
        failureReason = op.failureReason,
    )
}
