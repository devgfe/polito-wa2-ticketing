package it.polito.wa2.payments.payments.domain

import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

enum class OperationKind { PAYMENT, REFUND }

enum class PaymentStatus {
    INITIATED,
    CREATED,
    AUTHORIZED,
    PROCESSING,
    CAPTURED,
    VOIDED,
    FAILED,
}

enum class RefundStatus {
    INITIATED,
    PENDING,
    COMPLETED,
    FAILED,
}

enum class FailureReason {
    PAYMENT_DECLINED,
    PAYMENT_EXPIRED,
    PAYER_ACTION_EXPIRED,
}

data class Payment(
    val id: Long,
    val orderId: Long,
    val status: PaymentStatus,
    val amountCents: Long,
    val currency: String,
    val createdAt: Instant,
    val expiresAt: Instant,
    val correlationId: UUID,
    val paypalOrderId: String?,
    val paymentUrl: String?,
    val paypalAuthorizationId: String?,
    val paypalCaptureId: String?,
    val failureReason: String?,
)

data class Refund(
    val id: Long,
    val orderId: Long,
    val status: RefundStatus,
    val amountCents: Long,
    val currency: String,
    val createdAt: Instant,
    val correlationId: UUID,
    val paypalRefundId: String?,
    val failureReason: String?,
)

data class WebhookEvent(
    val eventId: String,
    val eventType: String,
    val resourceJson: String,
    val receivedAt: Instant,
)

fun formatMoney(
    cents: Long,
    currency: String,
): Map<String, String> =
    mapOf(
        "amount" to BigDecimal.valueOf(cents, 2).toPlainString(),
        "currency" to currency,
    )

fun parseAmountToCents(raw: String): Long {
    val bd = BigDecimal(raw)
    require(bd.scale() <= 2) { "amount must have at most 2 decimal places" }
    val cents = bd.movePointRight(2).longValueExact()
    require(cents > 0) { "amount must be positive" }
    return cents
}
