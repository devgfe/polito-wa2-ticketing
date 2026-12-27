package it.polito.wa2.inventoryorders.orders.store

import it.polito.wa2.inventoryorders.errors.PaymentsUnavailable
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.service.PaymentCreated
import it.polito.wa2.inventoryorders.orders.service.PaymentsGateway
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.stereotype.Repository
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.net.URI
import java.time.Instant

/** HTTP adapter for `POST /api/v1/payments` on Payments (ADR-0004, ADR-0010). */
@Repository
class HttpPaymentsClient(
    private val paymentsClient: RestClient,
    private val mapper: JsonMapper,
) : PaymentsGateway {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun createPayment(
        order: Order,
        expiresAt: Instant,
    ): PaymentCreated {
        val body =
            mapOf(
                "orderId" to order.id.toString(),
                "amount" to
                    mapOf(
                        "amount" to BigDecimal.valueOf(order.total.cents.value, 2).toPlainString(),
                        "currency" to order.currency.value,
                    ),
                "expiresAt" to expiresAt.toString(),
            )
        return try {
            val raw =
                paymentsClient
                    .post()
                    .uri("/api/v1/payments")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String::class.java)
                    ?: throw PaymentsUnavailable("empty response from Payments for order ${order.id}")
            val node = mapper.readTree(raw)
            val url =
                node.get("paymentUrl")?.asString()
                    ?: throw PaymentsUnavailable("Payments response for order ${order.id} missing paymentUrl")
            PaymentCreated(URI.create(url))
        } catch (e: PaymentsUnavailable) {
            throw e
        } catch (e: RestClientException) {
            log.warn("createPayment failed for order {}: {}", order.id, e.message)
            throw PaymentsUnavailable("Payments service unavailable for order ${order.id}")
        }
    }
}
