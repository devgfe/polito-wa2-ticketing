package it.polito.wa2.payments.saga

import it.polito.wa2.payments.paypal.PayPalClient
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class PaymentSagaManager(
    private val payPalClient: PayPalClient
) {
    private val logger = LoggerFactory.getLogger(PaymentSagaManager::class.java)

    fun createOrder(orderId: UUID, amount: Double, description: String): UUID {
        logger.info("Starting payment saga for order: {}", orderId)

        try {
            // Step 1: Authorize payment with PayPal
            val paymentId = payPalClient.authorizePayment(amount, "EUR", description, orderId)
            logger.info("Payment authorized for order: {}. Payment ID: {}", orderId, paymentId)

            // Step 2: Capture payment
            val captured = payPalClient.capturePayment(paymentId, amount)
            logger.info("Payment captured for order: {}. Success: {}", orderId, captured)

            // Step 3: Confirm payment
            val confirmed = payPalClient.confirmPayment(paymentId)
            logger.info("Payment confirmed for order: {}. Success: {}", orderId, confirmed)

            return orderId
        } catch (e: Exception) {
            logger.error("Payment saga failed for order: {}. Error: {}", orderId, e.message)
            throw RuntimeException("Payment saga failed", e)
        }
    }
}