package it.polito.wa2.payments.observability

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.util.UUID

const val REQUEST_ID_HEADER = "X-Request-Id"
const val CORRELATION_ID_KEY = "correlation_id"
const val CAUSATION_ID_KEY = "causation_id"

fun newCorrelationId(): UUID = UUID.randomUUID()

fun String.toUuidOrNull(): UUID? =
    try {
        UUID.fromString(this)
    } catch (_: IllegalArgumentException) {
        null
    }

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class CorrelationIdFilter : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        val id = request.getHeader(REQUEST_ID_HEADER)?.toUuidOrNull() ?: newCorrelationId()
        MDC.put(CORRELATION_ID_KEY, id.toString())
        response.setHeader(REQUEST_ID_HEADER, id.toString())
        try {
            chain.doFilter(request, response)
        } finally {
            MDC.remove(CORRELATION_ID_KEY)
            MDC.remove(CAUSATION_ID_KEY)
        }
    }
}

inline fun <T> withNewCorrelationId(block: () -> T): T {
    MDC.put(CORRELATION_ID_KEY, newCorrelationId().toString())
    try {
        return block()
    } finally {
        MDC.remove(CORRELATION_ID_KEY)
        MDC.remove(CAUSATION_ID_KEY)
    }
}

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

fun currentCorrelationId(): UUID = MDC.get(CORRELATION_ID_KEY)?.let(UUID::fromString) ?: newCorrelationId()

fun currentCausationId(): UUID = MDC.get(CAUSATION_ID_KEY)?.let(UUID::fromString) ?: currentCorrelationId()
