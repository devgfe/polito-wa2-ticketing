package it.polito.wa2.payments.paypal

import it.polito.wa2.payments.errors.PayPalUnavailable
import it.polito.wa2.payments.observability.currentCorrelationId
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.util.Base64

data class PayPalOrderCreated(
    val paypalOrderId: String,
    val approvalUrl: String,
)

sealed interface PayPalAuthorizationResult {
    data class Authorized(
        val authorizationId: String,
    ) : PayPalAuthorizationResult

    data object Declined : PayPalAuthorizationResult
}

sealed interface PayPalCaptureResult {
    data class Completed(
        val captureId: String,
    ) : PayPalCaptureResult

    data class Pending(
        val captureId: String,
    ) : PayPalCaptureResult

    data object Denied : PayPalCaptureResult
}

sealed interface PayPalRefundResult {
    data class Completed(
        val refundId: String,
    ) : PayPalRefundResult

    data class Pending(
        val refundId: String,
    ) : PayPalRefundResult

    data object Failed : PayPalRefundResult
}

interface PayPalGateway {
    fun createOrder(
        paymentId: Long,
        orderId: Long,
        amountCents: Long,
        currency: String,
    ): PayPalOrderCreated

    fun authorizeOrder(
        paymentId: Long,
        paypalOrderId: String,
    ): PayPalAuthorizationResult

    fun captureAuthorization(
        paymentId: Long,
        authorizationId: String,
        amountCents: Long,
        currency: String,
    ): PayPalCaptureResult

    fun voidAuthorization(
        paymentId: Long,
        authorizationId: String,
    )

    fun refundCapture(
        refundId: Long,
        captureId: String,
        amountCents: Long,
        currency: String,
    ): PayPalRefundResult

    fun getOrderStatus(paypalOrderId: String): String

    fun getCaptureStatus(captureId: String): String

    fun getRefundStatus(refundId: String): String
}

/**
 * HTTP adapter for the PayPal REST v2 API (ADR-0010).
 *
 * Uses `intent = AUTHORIZE`, deterministic `PayPal-Request-Id` headers derived from the payment/refund id
 * and operation, and logs the correlation id before and after every call (ADR-0009).
 */
@Component
class PayPalClient(
    private val restClient: RestClient,
    private val properties: PayPalProperties,
    private val mapper: JsonMapper,
    private val clock: Clock,
) : PayPalGateway {
    private val log = LoggerFactory.getLogger(javaClass)

    @Volatile
    private var cachedToken: CachedToken? = null

    override fun createOrder(
        paymentId: Long,
        orderId: Long,
        amountCents: Long,
        currency: String,
    ): PayPalOrderCreated {
        val requestId = "create-$paymentId"
        val body =
            mapOf(
                "intent" to "AUTHORIZE",
                "purchase_units" to
                    listOf(
                        mapOf(
                            "reference_id" to orderId.toString(),
                            "amount" to
                                mapOf(
                                    "currency_code" to currency,
                                    "value" to formatCents(amountCents),
                                ),
                        ),
                    ),
                "payment_source" to
                    mapOf(
                        "paypal" to
                            mapOf(
                                "experience_context" to
                                    mapOf(
                                        "return_url" to properties.returnUrl,
                                        "cancel_url" to properties.cancelUrl,
                                    ),
                            ),
                    ),
            )
        val node = post("/v2/checkout/orders", requestId, body, "createOrder")
        val paypalOrderId = node.get("id")?.asString() ?: throw PayPalUnavailable("PayPal response missing order id")
        val approvalUrl =
            node
                .get("links")
                ?.firstOrNull { link ->
                    val rel = link.get("rel")?.asString()
                    rel == "approve" || rel == "payer-action"
                }?.get("href")
                ?.asString()
                ?: throw PayPalUnavailable("PayPal response missing approval link")
        return PayPalOrderCreated(paypalOrderId, approvalUrl)
    }

    override fun authorizeOrder(
        paymentId: Long,
        paypalOrderId: String,
    ): PayPalAuthorizationResult {
        val requestId = "authorize-$paymentId"
        val node =
            try {
                post("/v2/checkout/orders/$paypalOrderId/authorize", requestId, emptyMap<String, Any>(), "authorizeOrder")
            } catch (e: PayPalUnavailable) {
                val cause = e.cause
                if (cause is RestClientResponseException && cause.statusCode.is4xxClientError && cause.statusCode.value() != 429) {
                    log.warn("PayPal declined authorization for payment {}: {}", paymentId, cause.statusCode)
                    return PayPalAuthorizationResult.Declined
                }
                throw e
            }
        val authorization =
            node
                .get("purchase_units")
                ?.get(0)
                ?.get("payments")
                ?.get("authorizations")
                ?.get(0)
                ?: return PayPalAuthorizationResult.Declined
        val status = authorization.get("status")?.asString()
        val id = authorization.get("id")?.asString()
        return if (id != null && (status == "CREATED" || status == "AUTHORIZED" || status == "PENDING")) {
            PayPalAuthorizationResult.Authorized(id)
        } else {
            PayPalAuthorizationResult.Declined
        }
    }

    override fun captureAuthorization(
        paymentId: Long,
        authorizationId: String,
        amountCents: Long,
        currency: String,
    ): PayPalCaptureResult {
        val requestId = "capture-$paymentId"
        val body =
            mapOf(
                "amount" to
                    mapOf(
                        "currency_code" to currency,
                        "value" to formatCents(amountCents),
                    ),
                "final_capture" to true,
            )
        val node =
            try {
                post("/v2/payments/authorizations/$authorizationId/capture", requestId, body, "captureAuthorization")
            } catch (e: PayPalUnavailable) {
                val cause = e.cause
                if (cause is RestClientResponseException && cause.statusCode.is4xxClientError && cause.statusCode.value() != 429) {
                    log.warn("PayPal denied capture for payment {}: {}", paymentId, cause.statusCode)
                    return PayPalCaptureResult.Denied
                }
                throw e
            }
        val captureId = node.get("id")?.asString() ?: throw PayPalUnavailable("PayPal capture response missing id")
        return when (node.get("status")?.asString()) {
            "COMPLETED" -> PayPalCaptureResult.Completed(captureId)
            "PENDING" -> PayPalCaptureResult.Pending(captureId)
            else -> PayPalCaptureResult.Denied
        }
    }

    override fun voidAuthorization(
        paymentId: Long,
        authorizationId: String,
    ) {
        val requestId = "void-$paymentId"
        val correlationId = currentCorrelationId()
        log.info("paypal call start op=voidAuthorization correlation_id={} request_id={}", correlationId, requestId)
        try {
            restClient
                .post()
                .uri("/v2/payments/authorizations/$authorizationId/void")
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${accessToken()}")
                .header("PayPal-Request-Id", requestId)
                .retrieve()
                .toBodilessEntity()
            log.info("paypal call done op=voidAuthorization correlation_id={} request_id={}", correlationId, requestId)
        } catch (e: RestClientResponseException) {
            // 422 on void typically means already voided/expired at PayPal: idempotent success for ADR-0010.
            if (e.statusCode.value() == 422 || e.statusCode.value() == 404) {
                log.info("paypal void already finalized op=voidAuthorization status={} correlation_id={}", e.statusCode, correlationId)
                return
            }
            log.error("paypal call failed op=voidAuthorization status={} correlation_id={}", e.statusCode, correlationId)
            throw PayPalUnavailable("PayPal voidAuthorization failed: ${e.statusCode}", e)
        } catch (e: RestClientException) {
            log.error("paypal call failed op=voidAuthorization correlation_id={} error={}", correlationId, e.message)
            throw PayPalUnavailable("PayPal voidAuthorization failed", e)
        }
    }

    override fun refundCapture(
        refundId: Long,
        captureId: String,
        amountCents: Long,
        currency: String,
    ): PayPalRefundResult {
        val requestId = "refund-$refundId"
        val body =
            mapOf(
                "amount" to
                    mapOf(
                        "currency_code" to currency,
                        "value" to formatCents(amountCents),
                    ),
            )
        val node =
            try {
                post("/v2/payments/captures/$captureId/refund", requestId, body, "refundCapture")
            } catch (e: PayPalUnavailable) {
                val cause = e.cause
                if (cause is RestClientResponseException && cause.statusCode.is4xxClientError && cause.statusCode.value() != 429) {
                    return PayPalRefundResult.Failed
                }
                throw e
            }
        val paypalRefundId = node.get("id")?.asString() ?: throw PayPalUnavailable("PayPal refund response missing id")
        return when (node.get("status")?.asString()) {
            "COMPLETED" -> PayPalRefundResult.Completed(paypalRefundId)
            "PENDING" -> PayPalRefundResult.Pending(paypalRefundId)
            else -> PayPalRefundResult.Failed
        }
    }

    override fun getOrderStatus(paypalOrderId: String): String =
        get("/v2/checkout/orders/$paypalOrderId", "getOrder")
            .get("status")
            ?.asString()
            ?: throw PayPalUnavailable("PayPal order response missing status")

    override fun getCaptureStatus(captureId: String): String =
        get("/v2/payments/captures/$captureId", "getCapture")
            .get("status")
            ?.asString()
            ?: throw PayPalUnavailable("PayPal capture response missing status")

    override fun getRefundStatus(refundId: String): String =
        get("/v2/payments/refunds/$refundId", "getRefund")
            .get("status")
            ?.asString()
            ?: throw PayPalUnavailable("PayPal refund response missing status")

    private fun post(
        path: String,
        requestId: String,
        body: Any,
        op: String,
    ): JsonNode {
        val correlationId = currentCorrelationId()
        log.info("paypal call start op={} correlation_id={} request_id={}", op, correlationId, requestId)
        return try {
            val raw =
                restClient
                    .post()
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer ${accessToken()}")
                    .header("PayPal-Request-Id", requestId)
                    .body(body)
                    .retrieve()
                    .body(String::class.java)
                    ?: throw PayPalUnavailable("empty response from PayPal $op")
            log.info("paypal call done op={} correlation_id={} request_id={}", op, correlationId, requestId)
            mapper.readTree(raw)
        } catch (e: RestClientResponseException) {
            log.error("paypal call failed op={} status={} correlation_id={}", op, e.statusCode, correlationId)
            throw PayPalUnavailable("PayPal $op failed: ${e.statusCode}", e)
        } catch (e: RestClientException) {
            log.error("paypal call failed op={} correlation_id={} error={}", op, correlationId, e.message)
            throw PayPalUnavailable("PayPal $op failed", e)
        }
    }

    private fun get(
        path: String,
        op: String,
    ): JsonNode {
        val correlationId = currentCorrelationId()
        log.info("paypal call start op={} correlation_id={}", op, correlationId)
        return try {
            val raw =
                restClient
                    .get()
                    .uri(path)
                    .accept(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer ${accessToken()}")
                    .retrieve()
                    .body(String::class.java)
                    ?: throw PayPalUnavailable("empty response from PayPal $op")
            log.info("paypal call done op={} correlation_id={}", op, correlationId)
            mapper.readTree(raw)
        } catch (e: RestClientResponseException) {
            log.error("paypal call failed op={} status={} correlation_id={}", op, e.statusCode, correlationId)
            throw PayPalUnavailable("PayPal $op failed: ${e.statusCode}", e)
        } catch (e: RestClientException) {
            log.error("paypal call failed op={} correlation_id={} error={}", op, correlationId, e.message)
            throw PayPalUnavailable("PayPal $op failed", e)
        }
    }

    private fun accessToken(): String {
        val now = clock.instant()
        val current = cachedToken
        if (current != null && current.expiresAt.isAfter(now)) return current.value

        val credentials =
            Base64
                .getEncoder()
                .encodeToString("${properties.clientId}:${properties.clientSecret}".toByteArray(Charsets.UTF_8))
        val form = LinkedMultiValueMap<String, String>().apply { add("grant_type", "client_credentials") }
        val correlationId = currentCorrelationId()
        log.info("paypal call start op=getAccessToken correlation_id={}", correlationId)
        return try {
            val raw =
                restClient
                    .post()
                    .uri("/v1/oauth2/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .header(HttpHeaders.AUTHORIZATION, "Basic $credentials")
                    .body(form)
                    .retrieve()
                    .body(String::class.java)
                    ?: throw PayPalUnavailable("empty OAuth2 response from PayPal")
            val node = mapper.readTree(raw)
            val token = node.get("access_token")?.asString() ?: throw PayPalUnavailable("PayPal OAuth2 response missing access_token")
            val expiresIn = node.get("expires_in")?.longValue() ?: 300L
            cachedToken = CachedToken(token, now.plusSeconds((expiresIn - 60).coerceAtLeast(30)))
            log.info("paypal call done op=getAccessToken correlation_id={}", correlationId)
            token
        } catch (e: RestClientException) {
            log.error("paypal call failed op=getAccessToken correlation_id={} error={}", correlationId, e.message)
            throw PayPalUnavailable("failed to fetch PayPal access token", e)
        }
    }

    private fun formatCents(cents: Long): String = BigDecimal.valueOf(cents, 2).toPlainString()

    private data class CachedToken(
        val value: String,
        val expiresAt: Instant,
    )
}
