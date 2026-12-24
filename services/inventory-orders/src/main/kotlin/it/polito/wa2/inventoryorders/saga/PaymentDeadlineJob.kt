package it.polito.wa2.inventoryorders.saga

import it.polito.wa2.inventoryorders.common.service.Envelope
import it.polito.wa2.inventoryorders.common.service.Inbox
import it.polito.wa2.inventoryorders.common.store.JsonEnvelopeCodec
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.*

@Component
class PaymentDeadlineJob(
    private val inbox: Inbox,
    private val codec: JsonEnvelopeCodec
) {
    private val logger = LoggerFactory.getLogger(PaymentDeadlineJob::class.java)
    private val pendingPayments = mutableMapOf<UUID, Instant>()

    @Scheduled(fixedRate = 60000) // Check every minute
    fun checkPaymentDeadlines() {
        logger.info("Checking payment deadlines...")
        val now = Instant.now()

        pendingPayments.forEach { (orderId, deadline) ->
            if (now.isAfter(deadline)) {
                logger.warn("Payment deadline exceeded for order: {}", orderId)
                // Handle deadline exceeded logic
                val deadlineExceededEvent = Envelope(
                    messageId = UUID.randomUUID(),
                    type = "PaymentDeadlineExceeded",
                    version = 1,
                    occurredAt = Instant.now(),
                    correlationId = UUID.randomUUID(),
                    causationId = UUID.randomUUID(),
                    key = orderId.toString(),
                    payload = mapOf(
                        "orderId" to orderId,
                        "deadline" to deadline.toString()
                    )
                )
                inbox.process(deadlineExceededEvent)
                pendingPayments.remove(orderId)
            }
        }
    }

    fun setPaymentDeadline(orderId: UUID, deadline: Instant) {
        pendingPayments[orderId] = deadline
    }
}