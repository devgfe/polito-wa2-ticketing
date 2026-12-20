package it.polito.wa2.inventoryorders.errors

import it.polito.wa2.inventoryorders.observability.CORRELATION_ID_KEY
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.TransientDataAccessException
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.web.ErrorResponse
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.WebRequest
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler
import java.net.URI

private const val PROBLEMS_BASE = "https://ticketing.example/problems/"
private const val RETRY_AFTER_SECONDS = 2

/**
 * The single place where every failure becomes a problem document (openapi.yaml, Problem).
 * 400: the request cannot be read. 422: a value that its type refuses. 503: retry later.
 */
@RestControllerAdvice
class ApiExceptionHandler : ResponseEntityExceptionHandler() {
    private val log = LoggerFactory.getLogger(ApiExceptionHandler::class.java)

    /** Our failures: one status and one stable code for each class. */
    @ExceptionHandler(AppException::class)
    fun app(ex: AppException): ResponseEntity<Any> {
        val (status, code, title) =
            when (ex) {
                is MalformedRequest -> Triple(400, "malformed_request", "Malformed request")
                is Forbidden -> Triple(403, "forbidden", "Forbidden")
                is NotFound -> Triple(404, "not_found", "Not found")
                is SeatTaken -> Triple(409, "seat_taken", "Seat taken")
                is SeatNotHeld -> Triple(409, "seat_not_held", "Seat not held")
                is HoldLimitReached -> Triple(409, "hold_limit_reached", "Hold limit reached")
                is SalesClosed -> Triple(409, "sales_closed", "Sales closed")
                is OrderNotCancellable -> Triple(409, "order_not_cancellable", "Order not cancellable")
                is HoldChanged -> Triple(412, "hold_changed", "Hold changed")
                is ValidationFailed -> Triple(422, "validation_failed", "Validation failed")
                is IdempotencyKeyReused -> Triple(422, "idempotency_key_reused", "Idempotency key reused")
                is PaymentsUnavailable -> Triple(503, "payments_unavailable", "Payments unavailable")
            }

        // 5xx is a defect or an outage; 409 and 412 are expected contention; the rest is a client mistake
        when (status) {
            in 500..599 -> log.error("{} {}: {}", status, code, ex.detail)
            409, 412 -> log.info("{} {}: {}", status, code, ex.detail)
            else -> log.debug("{} {}: {}", status, code, ex.detail)
        }

        val headers = if (status == 503) retryAfter() else HttpHeaders() // ADR-0004
        val errors = (ex as? ValidationFailed)?.errors
        return respond(status, code, title, ex.detail, headers, errors)
    }

    /**
     * The database is busy (no free connection, a lock held too long, a deadlock) or cannot be reached.
     * The request was valid: the same request, a moment later, can succeed.
     */
    @ExceptionHandler(
        CannotCreateTransactionException::class,
        TransientDataAccessException::class,
        DataAccessResourceFailureException::class,
    )
    fun databaseUnavailable(ex: Exception): ResponseEntity<Any> {
        log.error("database unavailable", ex)
        return respond(503, "service_unavailable", "Service unavailable", "the service is busy: retry later", retryAfter(), null)
    }

    /** The failures that Spring detects before the controller runs: the request cannot be read. */
    override fun handleExceptionInternal(
        ex: Exception,
        body: Any?,
        headers: HttpHeaders,
        statusCode: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any>? {
        // Spring's own detail is safe to show: it names the value, never the code
        val detail = (body as? ProblemDetail)?.detail ?: (ex as? ErrorResponse)?.body?.detail ?: "the request cannot be processed"
        return when (statusCode.value()) {
            400 -> app(MalformedRequest(detail))
            404 -> app(NotFound("resource"))
            else -> {
                // 405, 406, 415, ...: the code is the name of the status, such as method_not_allowed
                val status = HttpStatus.resolve(statusCode.value())
                log.debug("{}: {}", statusCode.value(), detail)
                respond(
                    statusCode.value(),
                    status?.name?.lowercase() ?: "error",
                    status?.reasonPhrase ?: "Error",
                    detail,
                    headers, // keeps Allow on a 405
                    null,
                )
            }
        }
    }

    /** Anything else is a defect: the full error in the log, an opaque 500 outside. */
    @ExceptionHandler(Exception::class)
    fun unexpected(ex: Exception): ResponseEntity<Any> {
        log.error("unhandled exception", ex)
        return respond(500, "internal_error", "Internal error", "an unexpected error occurred", HttpHeaders(), null)
    }

    /**
     * One problem document, with the fields that openapi.yaml requires: type, title, status, detail, code.
     * correlationId is the correlation id of the request: the same as in the log records of the failure.
     */
    private fun respond(
        status: Int,
        code: String,
        title: String,
        detail: String,
        headers: HttpHeaders,
        errors: List<FieldViolation>?,
    ): ResponseEntity<Any> {
        val body =
            ProblemDetail.forStatusAndDetail(HttpStatusCode.valueOf(status), detail).apply {
                type = URI.create(PROBLEMS_BASE + code.replace('_', '-'))
                this.title = title
                setProperty("code", code)
                if (errors != null) setProperty("errors", errors)
                MDC.get(CORRELATION_ID_KEY)?.let { setProperty("correlationId", it) }
            }
        return ResponseEntity.status(status).headers(headers).body(body)
    }

    /** Retry-After on a 503: after how many seconds the client may try again. */
    private fun retryAfter() = HttpHeaders().apply { set(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS.toString()) }
}
