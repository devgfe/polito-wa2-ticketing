package it.polito.wa2.payments.payments.service

import it.polito.wa2.payments.payments.domain.Payment
import it.polito.wa2.payments.payments.domain.PaymentStatus
import it.polito.wa2.payments.payments.domain.Refund
import it.polito.wa2.payments.payments.domain.RefundStatus
import it.polito.wa2.payments.payments.domain.WebhookEvent
import java.time.Instant
import java.util.UUID

sealed interface OperationRecord {
    data class PaymentOp(
        val payment: Payment,
    ) : OperationRecord

    data class RefundOp(
        val refund: Refund,
    ) : OperationRecord
}

interface PaymentStore {
    fun listByOrderId(orderId: Long): List<OperationRecord>

    fun findOperationById(id: Long): OperationRecord?

    fun findActivePaymentForUpdate(orderId: Long): Payment?

    fun findLatestPaymentForUpdate(orderId: Long): Payment?

    fun findPaymentByPaypalOrderId(paypalOrderId: String): Payment?

    fun findPaymentByPaypalAuthorizationId(authorizationId: String): Payment?

    fun findPaymentByPaypalCaptureId(captureId: String): Payment?

    fun findNonFinalPayments(): List<Payment>

    fun createPayment(
        orderId: Long,
        amountCents: Long,
        currency: String,
        expiresAt: Instant,
        correlationId: UUID,
        createdAt: Instant,
    ): Payment

    fun updatePayment(
        paymentId: Long,
        status: PaymentStatus,
        paypalOrderId: String? = null,
        paymentUrl: String? = null,
        paypalAuthorizationId: String? = null,
        paypalCaptureId: String? = null,
        failureReason: String? = null,
    ): Payment

    fun findActiveRefundForUpdate(orderId: Long): Refund?

    fun findRefundByPaypalRefundId(paypalRefundId: String): Refund?

    fun findPendingRefunds(): List<Refund>

    fun createRefund(
        orderId: Long,
        amountCents: Long,
        currency: String,
        correlationId: UUID,
        createdAt: Instant,
    ): Refund

    fun updateRefund(
        refundId: Long,
        status: RefundStatus,
        paypalRefundId: String? = null,
        failureReason: String? = null,
    ): Refund

    fun recordWebhook(
        eventId: String,
        eventType: String,
        resourceJson: String,
        receivedAt: Instant,
    ): Boolean

    fun claimUnprocessedWebhooks(batchSize: Int): List<WebhookEvent>

    fun markWebhookProcessed(
        eventId: String,
        processedAt: Instant,
    )
}
