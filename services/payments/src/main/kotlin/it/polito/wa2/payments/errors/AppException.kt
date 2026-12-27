package it.polito.wa2.payments.errors

sealed class AppException(
    val detail: String,
) : RuntimeException(detail)

class MalformedRequest(
    detail: String,
) : AppException(detail)

data class FieldViolation(
    val field: String,
    val code: String,
    val detail: String,
)

class ValidationFailed(
    val errors: List<FieldViolation>,
) : AppException("the request has invalid fields")

class InvalidSignature(
    detail: String,
) : AppException(detail)

class NotFound(
    what: String,
) : AppException("$what not found")

class AmountMismatch(
    detail: String,
) : AppException(detail)

class PayPalUnavailable(
    detail: String,
    cause: Throwable? = null,
) : AppException(detail) {
    init {
        if (cause != null) initCause(cause)
    }
}
