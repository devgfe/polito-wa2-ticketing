package it.polito.wa2.inventoryorders.saga

import it.polito.wa2.inventoryorders.observability.CORRELATION_ID_KEY
import it.polito.wa2.inventoryorders.observability.withNewCorrelationId
import it.polito.wa2.inventoryorders.orders.service.OrderRepository
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.dao.DataAccessException
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Maximum number of orders claimed per run of the deadline job (ADR-0010). */
private const val BATCH_SIZE = 500

/**
 * The deadlines of the purchase saga (ADR-0010): every 10 s, on every replica, the orders whose
 * deadline has passed are moved on: a payment window that expired closes the order and starts the
 * compensation, and a capture or a void that did not get an answer is sent again.
 *
 * A run has its own correlation id; each order it moves is logged and emits commands with the
 * correlation id of the order and the identifier of the run as causation (ADR-0009).
 */
@Component
class PaymentDeadlineJob(
    private val orders: OrderRepository,
    private val saga: PaymentSagaManager,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelay = 10_000, timeUnit = TimeUnit.MILLISECONDS)
    fun run() {
        withNewCorrelationId {
            val runId = UUID.fromString(MDC.get(CORRELATION_ID_KEY))
            val expiredIds =
                try {
                    orders.claimExpiredSagaOrders(clock.instant(), BATCH_SIZE)
                } catch (e: DataAccessException) {
                    log.warn("could not claim expired saga orders: {}", e.mostSpecificCause.message)
                    return@withNewCorrelationId
                }
            expiredIds.forEach { orderId ->
                try {
                    saga.handleDeadline(orderId, runId)
                } catch (e: Exception) {
                    log.error("could not advance saga deadline for order {}: {}", orderId, e.message)
                }
            }
        }
    }
}
