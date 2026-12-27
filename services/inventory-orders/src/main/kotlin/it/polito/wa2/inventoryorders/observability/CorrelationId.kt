package it.polito.wa2.inventoryorders.observability

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.util.UUID

/** Header with the correlation id of a request: received from the caller, returned to it, forwarded to the services called. */
const val REQUEST_ID_HEADER = "X-Request-Id"

/** Key of the correlation id in the MDC: logging.pattern.correlation writes it in every log record. */
const val CORRELATION_ID_KEY = "correlation_id"

/** Key of the causation id in the MDC: what caused the current work, while handling a message or a job (ADR-0009). */
const val CAUSATION_ID_KEY = "causation_id"

/** Correlation id of a request or of a job run: a UUID. */
data class CorrelationId(
    val value: UUID,
) {
    override fun toString() = value.toString()
}

/** The id sent by the caller, if it is a UUID; otherwise null, and a new one is used. */
fun String.toCorrelationIdOrNull(): CorrelationId? =
    try {
        CorrelationId(UUID.fromString(this))
    } catch (_: IllegalArgumentException) {
        null
    }

fun newCorrelationId() = CorrelationId(UUID.randomUUID())

/**
 * Gives every request a correlation id: the X-Request-Id of the caller (normally the gateway),
 * or a new one when the service is called directly or the caller sent no UUID.
 * The id is in every log record of the request, in the response header and, on failure, in the problem document.
 * It runs before every other filter, so that their log records carry the id too.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class CorrelationIdFilter : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        val id = request.getHeader(REQUEST_ID_HEADER)?.toCorrelationIdOrNull() ?: newCorrelationId()
        MDC.put(CORRELATION_ID_KEY, id.toString())
        response.setHeader(REQUEST_ID_HEADER, id.toString())
        try {
            chain.doFilter(request, response)
        } finally {
            MDC.remove(CORRELATION_ID_KEY) // the thread may serve another request later
        }
    }
}

/**
 * Runs a scheduled job under a new correlation id. A job run is not started by a request,
 * so no filter gives it an id: this function gives each run its own, so that all the log
 * records of the same run can be found together, as for a request.
 */
inline fun <T> withNewCorrelationId(block: () -> T): T {
    MDC.put(CORRELATION_ID_KEY, newCorrelationId().toString())
    try {
        return block()
    } finally {
        MDC.remove(CORRELATION_ID_KEY)
    }
}

/**
 * Runs the handling of a message with the identifiers of the message in the log context (ADR-0009):
 * the correlation id of the action, and the id of the message that caused it. The context is cleared
 * afterwards, so the thread is not left with the identifiers of a finished message.
 */
inline fun <T> withCorrelation(
    correlationId: UUID,
    causationId: UUID,
    block: () -> T,
): T {
    MDC.put(CORRELATION_ID_KEY, correlationId.toString())
    MDC.put(CAUSATION_ID_KEY, causationId.toString())
    try {
        return block()
    } finally {
        MDC.remove(CORRELATION_ID_KEY)
        MDC.remove(CAUSATION_ID_KEY)
    }
}

/** Interceptor of a RestClient: the called service receives the correlation id of the current request or job run. */
fun correlationIdPropagation() =
    ClientHttpRequestInterceptor { request, body, execution ->
        MDC.get(CORRELATION_ID_KEY)?.let { request.headers.set(REQUEST_ID_HEADER, it) }
        execution.execute(request, body)
    }
