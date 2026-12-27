package it.polito.wa2.gateway

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpServletResponseWrapper
import org.slf4j.MDC
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.util.UUID

/** Header with the correlation id of a request: received from the client, returned to it, forwarded to the service. */
private const val REQUEST_ID_HEADER = "X-Request-Id"

/** Key of the correlation id in the MDC: logging.pattern.correlation writes it in every log record. */
private const val CORRELATION_ID_KEY = "correlation_id"

/** Correlation id of a request: a UUID. */
private data class CorrelationId(
    val value: UUID,
) {
    override fun toString() = value.toString()
}

/** The id sent by the client, if it is a UUID; otherwise null, and a new one is used. */
private fun String.toCorrelationIdOrNull(): CorrelationId? =
    try {
        CorrelationId(UUID.fromString(this))
    } catch (_: IllegalArgumentException) {
        null
    }

private fun newCorrelationId() = CorrelationId(UUID.randomUUID())

/**
 * Gives every request a correlation id: the X-Request-Id of the client if it is a UUID, or a new one.
 * The id is in every log record of the request and returns to the client, also when the gateway itself
 * answers with an error; correlationIdPropagation forwards it to the service.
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
            chain.doFilter(request, ResponseWithId(response))
        } finally {
            MDC.remove(CORRELATION_ID_KEY) // the thread may serve another request later
        }
    }
}

/**
 * Interceptor of a RestClient: the service receives the correlation id of the current request,
 * in place of the X-Request-Id of the client, which may be missing or not a UUID.
 */
fun correlationIdPropagation() =
    ClientHttpRequestInterceptor { request, body, execution ->
        MDC.get(CORRELATION_ID_KEY)?.let { request.headers.set(REQUEST_ID_HEADER, it) }
        execution.execute(request, body)
    }

/**
 * The response that the gateway writes: the service returns the same X-Request-Id,
 * which replaces the one set by the filter instead of being added a second time.
 */
private class ResponseWithId(
    response: HttpServletResponse,
) : HttpServletResponseWrapper(response) {
    override fun addHeader(
        name: String,
        value: String?,
    ) {
        if (name.equals(REQUEST_ID_HEADER, ignoreCase = true)) setHeader(name, value) else super.addHeader(name, value)
    }
}
