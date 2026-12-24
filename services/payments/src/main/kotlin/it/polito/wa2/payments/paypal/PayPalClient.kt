package it.polito.wa2.payments.paypal

import org.slf4j.LoggerFactory
import org.springframework.http.*
import org.springframework.stereotype.Component
import org.springframework.web.client.RestTemplate
import java.util.*

@Component
class PayPalClient(
    private val restTemplate: RestTemplate,
    private val paypalProperties: PayPalProperties
)
import org.slf4j.LoggerFactory
import org.springframework.http.*
import org.springframework.stereotype.Component
import org.springframework.web.client.RestTemplate
import java.util.*

@Component
class PayPalClient(
    private val restTemplate: RestTemplate,
    private val paypalProperties: PayPalProperties
) {
    private val logger = LoggerFactory.getLogger(PayPalClient::class.java)

    fun authorizePayment(amount: Double, currency: String, description: String, orderId: UUID): String {
        val url = "${paypalProperties.baseUrl}/v2/checkout/orders"
        val requestBody = mapOf(
            "intent" to "AUTHORIZE",
            "purchase_units" to listOf(
                mapOf(
                    "amount" to mapOf(
                        "currency_code" to currency,
                        "value" to "$%.2f".format(amount)
                    ),
                    "description" to description
                )
            )
        )

        val headers = HttpHeaders().apply {
            contentType = MediaType.APPLICATION_JSON
            set("Authorization", "Bearer ${getAccessToken()}")
            set("PayPal-Request-Id", UUID.randomUUID().toString())
        }

        val request = HttpEntity(requestBody, headers)

        try {
            val response = restTemplate.postForEntity(url, request, Map::class.java)
            if (response.statusCode == HttpStatus.CREATED) {
                val paymentId = response.body?.get("id") as? String ?: throw RuntimeException("Payment ID not found in response")
                logger.info("Payment authorized for order: {}. Payment ID: {}", orderId, paymentId)
                return paymentId
            } else {
                logger.error("Failed to authorize payment for order: {}. Status: {}", orderId, response.statusCode)
                throw RuntimeException("Failed to authorize payment: ${response.statusCode}")
            }
        } catch (e: Exception) {
            logger.error("Error authorizing payment for order: {}. Error: {}", orderId, e.message)
            throw RuntimeException("Error authorizing payment", e)
        }
    }

    fun capturePayment(paymentId: String, amount: Double): Boolean {
        val url = "${paypalProperties.baseUrl}/v2/checkout/orders/$paymentId/capture"
        val requestBody = mapOf(
            "amount" to mapOf(
                "currency_code" to "EUR",
                "value" to "$%.2f".format(amount)
            )
        )

        val headers = HttpHeaders().apply {
            contentType = MediaType.APPLICATION_JSON
            set("Authorization", "Bearer ${getAccessToken()}")
            set("PayPal-Request-Id", UUID.randomUUID().toString())
        }

        val request = HttpEntity(requestBody, headers)

        try {
            val response = restTemplate.postForEntity(url, request, Map::class.java)
            if (response.statusCode == HttpStatus.OK) {
                logger.info("Payment captured. Payment ID: {}", paymentId)
                return true
            } else {
                logger.error("Failed to capture payment. Payment ID: {}. Status: {}", paymentId, response.statusCode)
                throw RuntimeException("Failed to capture payment: ${response.statusCode}")
            }
        } catch (e: Exception) {
            logger.error("Error capturing payment. Payment ID: {}. Error: {}", paymentId, e.message)
            throw RuntimeException("Error capturing payment", e)
        }
    }

    fun confirmPayment(paymentId: String): Boolean {
        val url = "${paypalProperties.baseUrl}/v2/checkout/orders/$paymentId"

        val headers = HttpHeaders().apply {
            accept = listOf(MediaType.APPLICATION_JSON)
            set("Authorization", "Bearer ${getAccessToken()}")
            set("PayPal-Request-Id", UUID.randomUUID().toString())
        }

        val request = HttpEntity<Any>(headers)

        try {
            val response = restTemplate.exchange(url, HttpMethod.GET, request, Map::class.java)
            if (response.statusCode == HttpStatus.OK) {
                val status = response.body?.get("status") as? String ?: throw RuntimeException("Status not found in response")
                logger.info("Payment confirmed. Payment ID: {}. Status: {}", paymentId, status)
                return status == "COMPLETED"
            } else {
                logger.error("Failed to confirm payment. Payment ID: {}. Status: {}", paymentId, response.statusCode)
                throw RuntimeException("Failed to confirm payment: ${response.statusCode}")
            }
        } catch (e: Exception) {
            logger.error("Error confirming payment. Payment ID: {}. Error: {}", paymentId, e.message)
            throw RuntimeException("Error confirming payment", e)
        }
    }

    private fun getAccessToken(): String {
        val url = "https://api.sandbox.paypal.com/v1/oauth2/token"
        val requestBody = mapOf(
            "grant_type" to "client_credentials"
        )

        val headers = HttpHeaders().apply {
            contentType = MediaType.APPLICATION_FORM_URLENCODED
            set("Authorization", "Basic ${Base64.getEncoder().encodeToString("${paypalProperties.clientId}:${paypalProperties.clientSecret}".toByteArray())}")
        }

        val request = HttpEntity(requestBody, headers)

        try {
            val response = restTemplate.postForEntity(url, request, Map::class.java)
            if (response.statusCode == HttpStatus.OK) {
                val accessToken = response.body?.get("access_token") as? String ?: throw RuntimeException("Access token not found in response")
                logger.debug("Retrieved PayPal access token")
                return accessToken
            } else {
                logger.error("Failed to retrieve PayPal access token. Status: {}", response.statusCode)
                throw RuntimeException("Failed to retrieve access token: ${response.statusCode}")
            }
        } catch (e: Exception) {
            logger.error("Error retrieving PayPal access token. Error: {}", e.message)
            throw RuntimeException("Error retrieving access token", e)
        }
    }
}