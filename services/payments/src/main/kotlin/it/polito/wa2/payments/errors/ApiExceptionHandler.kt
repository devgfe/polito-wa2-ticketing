package it.polito.wa2.payments.errors

import it.polito.wa2.payments.observability.CORRELATION_ID_KEY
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

@RestControllerAdvice
class ApiExceptionHandler : ResponseEntityExceptionHandler() {
    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(AppException::class)
    fun app(ex: AppException): ResponseEntity<Any> {
        val (status, code, title) =
            when (ex) {
                is MalformedRequest -> Triple(400, "malformed_request", "Malformed request")
                is InvalidSignature -> Triple(401, "invalid_signature", "Invalid signature")
                is NotFound -> Triple(404, "not_found", "Not found")
                is ValidationFailed -> Triple(422, "validation_failed", "Validation failed")
                is AmountMismatch -> Triple(422, "amount_mismatch", "Amount mismatch")
                is PayPalUnavailable -> Triple(503, "paypal_unavailable", "PayPal unavailable")
            }
        when (status) {
            in 500..599 -> log.error("{} {}: {}", status, code, ex.detail)
            else -> log.debug("{} {}: {}", status, code, ex.detail)
        }
        val headers = if (status == 503) retryAfter() else HttpHeaders()
        val errors = (ex as? ValidationFailed)?.errors
        return respond(status, code, title, ex.detail, headers, errors)
    }

    @ExceptionHandler(
        CannotCreateTransactionException::class,
        TransientDataAccessException::class,
        DataAccessResourceFailureException::class,
    )
    fun databaseUnavailable(ex: Exception): ResponseEntity<Any> {
        log.error("database unavailable", ex)
        return respond(503, "paypal_unavailable", "Service unavailable", "the service is busy: retry later", retryAfter(), null)
    }

    override fun handleExceptionInternal(
        ex: Exception,
        body: Any?,
        headers: HttpHeaders,
        statusCode: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any>? {
        val detail = (body as? ProblemDetail)?.detail ?: (ex as? ErrorResponse)?.body?.detail ?: "the request cannot be processed"
        return when (statusCode.value()) {
            400 -> app(MalformedRequest(detail))
            404 -> app(NotFound("resource"))
            else -> {
                val status = HttpStatus.resolve(statusCode.value())
                respond(
                    statusCode.value(),
                    status?.name?.lowercase() ?: "error",
                    status?.reasonPhrase ?: "Error",
                    detail,
                    headers,
                    null,
                )
            }
        }
    }

    @ExceptionHandler(Exception::class)
    fun unexpected(ex: Exception): ResponseEntity<Any> {
        log.error("unhandled exception", ex)
        return respond(500, "internal_error", "Internal error", "an unexpected error occurred", HttpHeaders(), null)
    }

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

    private fun retryAfter() = HttpHeaders().apply { set(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS.toString()) }
}
