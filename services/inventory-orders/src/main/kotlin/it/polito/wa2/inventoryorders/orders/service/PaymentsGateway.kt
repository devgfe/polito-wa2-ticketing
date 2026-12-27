package it.polito.wa2.inventoryorders.orders.service

import it.polito.wa2.inventoryorders.orders.domain.Order
import java.net.URI
import java.time.Instant

data class PaymentCreated(
    val paymentUrl: URI,
)

/** Port for the synchronous `createPayment` call to Payments (ADR-0004, ADR-0010). */
interface PaymentsGateway {
    fun createPayment(
        order: Order,
        expiresAt: Instant,
    ): PaymentCreated
}
