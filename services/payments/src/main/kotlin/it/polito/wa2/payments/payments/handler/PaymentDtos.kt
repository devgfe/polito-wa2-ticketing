package it.polito.wa2.payments.payments.handler

import com.fasterxml.jackson.annotation.JsonInclude
import it.polito.wa2.payments.errors.FieldViolation
import it.polito.wa2.payments.errors.ValidationFailed
import it.polito.wa2.payments.payments.domain.Payment
import it.polito.wa2.payments.payments.domain.Refund
import it.polito.wa2.payments.payments.domain.formatMoney
import it.polito.wa2.payments.payments.domain.parseAmountToCents
import it.polito.wa2.payments.payments.service.OperationRecord
import java.time.Instant

data class MoneyDto(
    val amount: String,
    val currency: String,
)

data class PaymentInput(
    val orderId: String,
    val amount: MoneyDto,
    val expiresAt: Instant,
)

data class ValidatedPaymentInput(
    val orderId: Long,
    val amountCents: Long,
    val currency: String,
    val expiresAt: Instant,
)

fun PaymentInput.validate(): ValidatedPaymentInput {
    val errors = mutableListOf<FieldViolation>()
    val parsedOrderId =
        orderId.toLongOrNull()?.takeIf { it >= 1 }
            ?: run {
                errors += FieldViolation("orderId", "invalid_format", "orderId must be a positive integer string")
                0L
            }
    val parsedAmount =
        try {
            parseAmountToCents(amount.amount)
        } catch (e: RuntimeException) {
            errors += FieldViolation("amount.amount", "invalid_format", e.message ?: "invalid amount")
            0L
        }
    if (!Regex("^[A-Z]{3}$").matches(amount.currency)) {
        errors += FieldViolation("amount.currency", "invalid_format", "currency must be three capital letters")
    }
    if (errors.isNotEmpty()) throw ValidationFailed(errors)
    return ValidatedPaymentInput(parsedOrderId, parsedAmount, amount.currency, expiresAt)
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class PspOperationResponse(
    val id: String,
    val orderId: String,
    val kind: String,
    val status: String,
    val amount: MoneyDto,
    val createdAt: Instant,
    val expiresAt: Instant? = null,
    val paymentUrl: String? = null,
    val failureReason: String? = null,
)

data class PspOperationListResponse(
    val items: List<PspOperationResponse>,
)

fun Payment.toDto(): PspOperationResponse {
    val m = formatMoney(amountCents, currency)
    return PspOperationResponse(
        id = id.toString(),
        orderId = orderId.toString(),
        kind = "PAYMENT",
        status = status.name,
        amount = MoneyDto(m.getValue("amount"), m.getValue("currency")),
        createdAt = createdAt,
        expiresAt = expiresAt,
        paymentUrl = if (status.name == "CREATED") paymentUrl else null,
        failureReason = failureReason,
    )
}

fun Refund.toDto(): PspOperationResponse {
    val m = formatMoney(amountCents, currency)
    return PspOperationResponse(
        id = id.toString(),
        orderId = orderId.toString(),
        kind = "REFUND",
        status = status.name,
        amount = MoneyDto(m.getValue("amount"), m.getValue("currency")),
        createdAt = createdAt,
        failureReason = failureReason,
    )
}

fun OperationRecord.toDto(): PspOperationResponse =
    when (this) {
        is OperationRecord.PaymentOp -> payment.toDto()
        is OperationRecord.RefundOp -> refund.toDto()
    }
